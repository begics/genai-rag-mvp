"""Promote scraped golden candidates that a named reviewer approved; nothing is approved automatically."""
import argparse
import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path

MAX_FIXTURE_CHARS = 8000  # Must match ReviewedSourceCorpus.MAX_FIXTURE_CHARS.
DECISIONS = ("APPROVED", "REJECTED")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def candidates(snapshot):
    """Read every category report and check each fixture against its recorded hash."""
    reports = sorted(snapshot.glob("*/golden-candidates.json"))
    if not reports:
        raise ValueError("No golden-candidates.json found in the snapshot")
    documents, cases, sources, report_hashes = {}, {}, {}, {}
    for path in reports:
        raw = path.read_bytes()
        report = json.loads(raw)
        if report.get("reviewStatus") != "REVIEW_REQUIRED":
            raise ValueError("Unexpected review status in " + path.parent.name)
        report_hashes[path.parent.name] = digest(raw)
        recorded = {source["fixture"]: source for source in report["sources"]}
        for document in report["corpus"]["documents"]:
            name = document["id"]
            source = recorded.get(name)
            content = document["content"].encode("utf-8")
            if (name in documents or source is None or digest(content) != source["fixtureSha256"]
                    or (path.parent / (name + ".txt")).read_bytes() != content):
                raise ValueError("Fixture does not match its recorded hash: " + name)
            if len(document["content"]) > MAX_FIXTURE_CHARS:
                raise ValueError("Fixture exceeds the evaluation size bound: " + name)
            documents[name] = document
            sources[name] = {**source, "useCase": report.get("useCase", path.parent.name)}
        for case in report["corpus"]["cases"]:
            if case["id"] in cases or not set(case["evidence"]) <= set(recorded):
                raise ValueError("Duplicate or unsupported candidate: " + case["id"])
            cases[case["id"]] = case
    return documents, cases, sources, report_hashes


def template(snapshot, output):
    if output.exists():
        raise ValueError("Refusing to overwrite a decisions file")
    _, cases, _, _ = candidates(snapshot)
    output.write_text(json.dumps({"reviewer": "", "decisions": {
        name: {"decision": "PENDING", "question": case["question"], "required": case["required"],
               "evidence": case["evidence"]} for name, case in cases.items()}}, indent=2) + "\n", encoding="utf-8")
    return len(cases)


def promote(snapshot, decisions_file, output):
    if output.exists():
        raise ValueError("Refusing to overwrite a reviewed corpus")
    documents, cases, sources, report_hashes = candidates(snapshot)
    review = json.loads(decisions_file.read_text(encoding="utf-8"))
    reviewer = review.get("reviewer")
    if not isinstance(reviewer, str) or not reviewer.strip():
        raise ValueError("A named reviewer is required")
    decisions = {name: (entry.get("decision") if isinstance(entry, dict) else entry)
                 for name, entry in review.get("decisions", {}).items()}
    if set(decisions) != set(cases) or not set(decisions.values()) <= set(DECISIONS):
        raise ValueError("Every candidate needs exactly one APPROVED or REJECTED decision")
    approved = [case for name, case in cases.items() if decisions[name] == "APPROVED"]
    negatives = sum(case["negative"] for case in approved)
    if not negatives or negatives == len(approved):
        raise ValueError("Approve at least one answerable and one unanswerable case")
    used = sorted({name for case in approved for name in case["evidence"]})
    result = {"schemaVersion": 1, "reviewStatus": "APPROVED", "reviewer": reviewer.strip(),
              "reviewedAt": datetime.now(timezone.utc).isoformat(),
              "candidateReportSha256": report_hashes,
              "rejected": sorted(name for name, value in decisions.items() if value == "REJECTED"),
              "sources": [sources[name] for name in used],
              "corpus": {"version": 1,
                         "description": "Reviewed public-source cases promoted from scraped candidates.",
                         "documents": [documents[name] for name in used], "cases": approved}}
    output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("command", choices=["template", "promote"])
    cli.add_argument("--snapshot", type=Path, required=True)
    cli.add_argument("--decisions", type=Path, required=True)
    cli.add_argument("--output", type=Path)
    args = cli.parse_args()
    if args.command == "template":
        print(template(args.snapshot, args.decisions), "candidates written as PENDING; review each one.")
    else:
        if args.output is None:
            cli.error("promote requires --output")
        report = promote(args.snapshot, args.decisions, args.output)
        print(len(report["corpus"]["cases"]), "approved,", len(report["rejected"]), "rejected; reviewer:",
              report["reviewer"])
