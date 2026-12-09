"""Integrate explicitly scoped edits without changing the maintainer checkout."""

import asyncio
import subprocess
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path, PurePosixPath
from tempfile import TemporaryDirectory

from crewai.flow.flow import start
from pydantic import Field

from flow import DesignFlow, Handoff


ROOTS = {
    "frontend": ("frontend-next-service/public/", "frontend-service/public/"),
    "backend": ("rag-services/", "platform-core/"),
    "e2e": ("tests/rag-evaluation/src/test/",),
}
SUFFIXES = {".java", ".js", ".ts", ".tsx", ".css", ".html"}


class Edits(Handoff):
    files: dict[str, str] = Field(max_length=12)


class Verdict(Handoff):
    findings: dict[str, str]
    blockers: dict[str, str] = Field(default_factory=dict)


def git(repo, *args):
    return subprocess.run(
        ["git", "--literal-pathspecs", "-c", "core.hooksPath=/dev/null", "-C", str(repo), *args],
        check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30,
    ).stdout


def read_grants(repo, base, grants):
    seen = set()
    evidence = {}
    for role, paths in grants.items():
        evidence[role] = {}
        for path in paths:
            p = PurePosixPath(path)
            if (role not in ROOTS or p.as_posix() != path or p.is_absolute()
                    or ".." in p.parts or any(part.startswith(".") for part in p.parts)
                    or not path.startswith(ROOTS[role]) or p.suffix not in SUFFIXES
                    or path in seen or any(word in path.lower() for word in
                                          ("secret", "credential", "password", "token"))):
                raise ValueError(f"Invalid or overlapping file grant: {path}")
            entry = git(repo, "ls-tree", base, "--", path)
            if not entry.startswith((b"100644 blob ", b"100755 blob ")):
                raise ValueError(f"Not a tracked regular source file: {path}")
            blob = entry.split(b"\t", 1)[0].split()[2].decode("ascii")
            if int(git(repo, "cat-file", "-s", blob)) > 12_000:
                raise ValueError(f"Source file exceeds evidence limit: {path}")
            text = git(repo, "cat-file", "blob", blob).decode("utf-8")
            if "\x00" in text:
                raise ValueError(f"Binary source file: {path}")
            evidence[role][path] = text
            seen.add(path)
    return evidence


class DeliveryFlow(DesignFlow):
    def __init__(self, issue, *, run_role, repo, branch, grants, runner=None):
        super().__init__(issue, run_role=run_role)
        self.repo = Path(repo).resolve()
        self.branch = branch
        self.grants = grants
        self.runner = runner
        self.evidence = {}

    def _ask(self, role, instruction, schema, **inputs):
        if role == "architect":
            inputs["approved_sources"] = self.evidence
        elif role == "backend" and schema is not Edits:
            inputs["approved_sources"] = self.evidence.get(role, {})
        return super()._ask(role, instruction, schema, **inputs)

    @start()
    async def design(self):
        return await asyncio.to_thread(self._design)

    def _design(self):
        repo = self.repo
        base = git(repo, "rev-parse", "HEAD^{commit}").decode().strip()
        if not self.branch.startswith("crew/"):
            raise ValueError("Use a delivery branch under crew/.")
        ref = "refs/heads/" + self.branch
        git(repo, "check-ref-format", ref)
        evidence = read_grants(repo, base, self.grants)
        self.evidence = evidence
        design = super()._design()
        context = design.model_dump(mode="json")
        active = [role for role in ROOTS if role in design.active]
        for role in active:
            if role != "e2e" and not evidence.get(role):
                raise ValueError(f"Missing maintainer file grants for {role}.")

        with TemporaryDirectory(prefix="change-brief-delivery-") as directory:
            paths = {}
            try:
                for role in ["integration", *[r for r in active if evidence.get(r)]]:
                    path = Path(directory).resolve() / role
                    git(repo, "worktree", "add", "--detach", str(path), base)
                    paths[role] = path

                def edit(role, **inputs):
                    originals = evidence.get(role, {})
                    if not originals:
                        return {}
                    changes = self._ask(role, "Return full replacement text for changed granted "
                                        "files only. Do not change suite commands or infrastructure.",
                                        Edits, sources=originals, design=context, **inputs).files
                    if changes.keys() - originals.keys() or any(
                            len(text.encode()) > 16_000 or "\x00" in text
                            for text in changes.values()):
                        raise ValueError(f"Invalid edit from {role}.")
                    return {name: text for name, text in changes.items()
                            if text.encode() != (paths[role] / name).read_bytes()}

                def stage(role, changes):
                    for name, text in changes.items():
                        for target in (paths[role], paths["integration"]):
                            file = target / name
                            if not file.is_file() or file.resolve() != file:
                                raise ValueError(f"Unsafe worktree destination: {name}")
                            file.write_bytes(text.encode())
                            git(target, "add", "--", name)

                with ThreadPoolExecutor(max_workers=2) as pool:
                    jobs = {role: pool.submit(edit, role) for role in active if role != "e2e"}
                    for role, job in jobs.items():
                        changes = job.result()
                        if not changes:
                            raise ValueError(f"Expected an implementation change from {role}.")
                        stage(role, changes)

                integration = paths["integration"]
                if "e2e" in active:
                    stage("e2e", edit("e2e", diff=self._diff(integration)))
                attempts = []
                for attempt in range(2):
                    diff = self._diff(integration)
                    revision = base
                    if diff:
                        tree = git(integration, "write-tree").decode().strip()
                        revision = git(integration, "commit-tree", tree, "-p", base,
                                       "-m", f"Crew candidate ({attempt + 1})").decode().strip()
                    verification = None
                    if diff and "frontend" in active and self.runner:
                        snapshot = Path(directory).resolve() / f"snapshot-{attempt}"
                        snapshot.mkdir()
                        git(integration, "checkout-index", "--all", f"--prefix={snapshot}/")
                        verification = self.runner(snapshot, revision)
                    stub_passed = bool(verification and verification.get("revision") == revision
                                       and verification.get("suite") == "frontend"
                                       and verification.get("target") == "stub"
                                       and verification.get("executed", 0) > 0
                                       and verification.get("passed") is True)
                    verdict = self._ask("reviewer", "Review each criterion against the diff and "
                                        "runner evidence. Return blockers keyed by owning role; "
                                        "use maintainer for missing coverage or infrastructure. "
                                        "Stub evidence does not verify live behavior.", Verdict,
                                        design=context, diff=diff, verification=verification)
                    if (verdict.findings.keys() != design.brief.criteria.keys()
                            or verdict.blockers.keys() - (set(active) | {"maintainer"})):
                        raise ValueError("Reviewer must address every criterion and name valid owners.")
                    attempts.append({"revision": revision, "verification": verification,
                                     "blockers": verdict.blockers})
                    if attempt or "maintainer" in verdict.blockers:
                        break
                    repaired = False
                    for role, blocker in verdict.blockers.items():
                        changes = edit(role, repair=blocker, diff=diff, verification=verification,
                                       current={name: (paths[role] / name).read_text()
                                                for name in evidence.get(role, {})})
                        stage(role, changes)
                        repaired |= bool(changes)
                    if not repaired:
                        break
                if diff:
                    git(repo, "update-ref", ref, revision, "0" * len(base))
                return {"base": base, "revision": revision, "branch": self.branch if diff else None,
                        "design": context,
                        "ready": bool(diff and stub_passed and "backend" not in active
                                      and not verdict.blockers),
                        "verification": verification, "review": verdict.findings,
                        "attempts": attempts}
            finally:
                for path in reversed(list(paths.values())):
                    git(repo, "worktree", "remove", "--force", str(path))

    @staticmethod
    def _diff(worktree):
        diff = git(worktree, "diff", "--cached", "--no-ext-diff", "--no-textconv")
        if len(diff) > 16_000:
            raise ValueError("Candidate diff exceeds review limit.")
        return diff.decode("utf-8")