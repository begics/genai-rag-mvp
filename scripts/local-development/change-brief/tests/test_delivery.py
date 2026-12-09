import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from delivery import DeliveryFlow, Edits, git, read_grants, Verdict
from flow import Brief, Design, Needs, Notes


class DeliveryTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.repo = Path(directory.name)
        git(self.repo, "init", "-q")
        git(self.repo, "config", "user.name", "Fixture")
        git(self.repo, "config", "user.email", "fixture@example.com")
        self.name = "frontend-next-service/public/file.js"
        self.file = self.repo / self.name
        self.file.parent.mkdir(parents=True)
        self.file.write_text("const value = 1;\n")
        (self.file.parent / "link.js").symlink_to("file.js")
        git(self.repo, "add", ".")
        git(self.repo, "commit", "-qm", "Fixture")
        self.base = git(self.repo, "rev-parse", "HEAD").decode().strip()

    def test_rejects_symlink_and_duplicate(self):
        for paths in ([self.name, self.name], [self.name.replace("file.js", "link.js")]):
            with self.assertRaises(ValueError):
                read_grants(self.repo, self.base, {"frontend": paths})

    def test_publishes_reviewed_candidate_without_editing_checkout(self):
        def role(name, prompt, schema):
            values = {
                Brief: {"criteria": {"1": "Use value two"}},
                Design: {"detail": "Change UI", "impacts": {"1": ["frontend"]}},
                Needs: {"interfaces": {}},
                Notes: {"detail": "No API changes"},
                Edits: {"files": {self.name: "const value = 2;\n"}},
                Verdict: {"findings": {"1": "Present in diff, not tested"}},
            }
            if schema is Verdict:
                self.assertIn("+const value = 2;", json.loads(prompt[1]["content"])["diff"])
            return json.dumps(values[schema])

        result = DeliveryFlow("Fixture", run_role=role, repo=self.repo, branch="crew/fixture",
                              grants={"frontend": [self.name]}).kickoff()
        self.assertFalse(result["ready"])
        self.assertEqual(git(self.repo, "show", f"crew/fixture:{self.name}"), b"const value = 2;\n")
        self.assertEqual(self.file.read_text(), "const value = 1;\n")
        self.assertEqual(git(self.repo, "rev-parse", "HEAD").decode().strip(), self.base)

    def test_repair_retests_exact_snapshot_and_rejects_stale_evidence(self):
        runs = []

        def runner(snapshot, revision):
            runs.append(revision)
            self.assertEqual((snapshot / self.name).read_text(),
                             f"const value = {len(runs) + 1};\n")
            return {"suite": "frontend", "target": "stub", "revision": runs[0],
                    "executed": 1, "passed": len(runs) == 2}

        def role(name, prompt, schema):
            inputs = json.loads(prompt[1]["content"])
            values = {
                Brief: {"criteria": {"1": "Use value three"}},
                Design: {"detail": "Change UI", "impacts": {"1": ["frontend"]}},
                Needs: {"interfaces": {}},
                Notes: {"detail": "No API changes"},
                Edits: {"files": {self.name: f"const value = {3 if 'repair' in inputs else 2};\n"}},
                Verdict: {"findings": {"1": "Reviewed"},
                          "blockers": {"frontend": "Fix value"} if len(runs) == 1 else {}},
            }
            return json.dumps(values[schema])

        result = DeliveryFlow("Fixture", run_role=role, repo=self.repo, branch="crew/repair",
                              grants={"frontend": [self.name]}, runner=runner).kickoff()
        self.assertEqual(len(set(runs)), 2)
        self.assertEqual(result["revision"], runs[-1])
        self.assertFalse(result["ready"])