import json
import tempfile
import unittest
from pathlib import Path

from promote_golden_candidates import digest, promote, template


class PromoteGoldenCandidatesTest(unittest.TestCase):
    def snapshot(self, root, content="Evaluation scope: {project}.\nPublic source text."):
        category = root / "snapshot" / "product-information"
        category.mkdir(parents=True)
        (category / "doc-1.txt").write_text(content, encoding="utf-8")
        cases = [{"id": "p1", "category": "public-source-fact", "question": "Which text?",
                  "required": ["Public source text"], "negative": False, "evidence": ["doc-1"], "rationale": "r"},
                 {"id": "n1", "category": "unmeasured-application-fact", "question": "Measured p99?",
                  "required": [], "negative": True, "evidence": ["doc-1"], "rationale": "r"},
                 {"id": "p2", "category": "public-source-fact", "question": "Other?",
                  "required": ["x"], "negative": False, "evidence": ["doc-1"], "rationale": "r"}]
        (category / "golden-candidates.json").write_text(json.dumps({
            "reviewStatus": "REVIEW_REQUIRED", "useCase": "product-information",
            "sources": [{"fixture": "doc-1", "fixtureSha256": digest(content.encode()), "url": "https://example"}],
            "corpus": {"version": 1, "description": "d", "documents": [{"id": "doc-1", "content": content}],
                       "cases": cases}}), encoding="utf-8")
        return root / "snapshot"

    def decide(self, root, reviewer="Reviewer Name", **decisions):
        path = root / "decisions.json"
        path.write_text(json.dumps({"reviewer": reviewer, "decisions": decisions}), encoding="utf-8")
        return path

    def test_template_lists_every_candidate_as_pending_and_cannot_be_promoted_unreviewed(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            snapshot = self.snapshot(root)
            self.assertEqual(3, template(snapshot, root / "decisions.json"))
            review = json.loads((root / "decisions.json").read_text())
            self.assertEqual({"PENDING"}, {entry["decision"] for entry in review["decisions"].values()})
            with self.assertRaises(ValueError):
                promote(snapshot, root / "decisions.json", root / "reviewed.json")
            with self.assertRaises(ValueError):
                template(snapshot, root / "decisions.json")
            self.assertFalse((root / "reviewed.json").exists())

    def test_promotes_only_approved_cases_with_reviewer_and_source_hashes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            snapshot = self.snapshot(root)
            decisions = self.decide(root, p1="APPROVED", n1={"decision": "APPROVED"}, p2="REJECTED")
            report = promote(snapshot, decisions, root / "reviewed.json")
            self.assertEqual("APPROVED", report["reviewStatus"])
            self.assertEqual("Reviewer Name", report["reviewer"])
            self.assertEqual(["p1", "n1"], [case["id"] for case in report["corpus"]["cases"]])
            self.assertEqual(["p2"], report["rejected"])
            document = report["corpus"]["documents"][0]
            self.assertEqual(digest(document["content"].encode()), report["sources"][0]["fixtureSha256"])
            self.assertEqual(report, json.loads((root / "reviewed.json").read_text()))
            with self.assertRaises(ValueError):
                promote(snapshot, decisions, root / "reviewed.json")

    def test_rejects_incomplete_anonymous_unknown_and_one_sided_reviews(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            snapshot = self.snapshot(root)
            for reviewer, decisions in (
                    ("Reviewer", {"p1": "APPROVED", "n1": "APPROVED"}),
                    (" ", {"p1": "APPROVED", "n1": "APPROVED", "p2": "REJECTED"}),
                    ("Reviewer", {"p1": "APPROVED", "n1": "APPROVED", "p2": "REJECTED", "other": "APPROVED"}),
                    ("Reviewer", {"p1": "APPROVED", "n1": "MAYBE", "p2": "REJECTED"}),
                    ("Reviewer", {"p1": "APPROVED", "n1": "REJECTED", "p2": "APPROVED"}),
                    ("Reviewer", {"p1": "REJECTED", "n1": "APPROVED", "p2": "REJECTED"})):
                with self.subTest(reviewer=reviewer, decisions=decisions), self.assertRaises(ValueError):
                    promote(snapshot, self.decide(root, reviewer, **decisions), root / "reviewed.json")
            self.assertFalse((root / "reviewed.json").exists())

    def test_changed_or_oversized_fixture_cannot_be_promoted(self):
        for change in ("edit", "oversize"):
            with self.subTest(change=change), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                snapshot = self.snapshot(root, "x" * 8001 if change == "oversize" else "Public source text.")
                if change == "edit":
                    (snapshot / "product-information" / "doc-1.txt").write_text("Edited after collection.")
                decisions = self.decide(root, p1="APPROVED", n1="APPROVED", p2="REJECTED")
                with self.assertRaises(ValueError):
                    promote(snapshot, decisions, root / "reviewed.json")
                self.assertFalse((root / "reviewed.json").exists())


if __name__ == "__main__":
    unittest.main()
