import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from benchmark_local_slm import MODELS, UNKNOWN, run


class LocalSlmBenchmarkTest(unittest.TestCase):
    def fixture(self, directory):
        corpus = Path(directory) / "corpus.json"
        cases = [{"id": str(index), "evidence": ["note"], "negative": index % 2 == 1,
                  "required": [] if index % 2 else ["BM25"], "question": "Question {project}"}
                 for index in range(4)]
        corpus.write_text(json.dumps({"corpus": {"documents": [
            {"id": "note", "content": "BM25 evidence {project}"}], "cases": cases}}))
        return corpus

    def test_records_all_generations_and_rejects_overwrite(self):
        counter = 0

        def provider(path, payload=None):
            nonlocal counter
            if path == "/api/tags":
                return {"models": [{"name": name, "digest": "test-digest"} for name in MODELS]}
            counter += 1
            return {"model": payload["model"], "done": True,
                    "message": {"content": UNKNOWN if counter % 2 == 0 else "BM25"},
                    "prompt_eval_count": 100, "eval_count": 5}

        with tempfile.TemporaryDirectory() as directory:
            corpus = self.fixture(directory)
            output = Path(directory) / "report.json"
            with patch("benchmark_local_slm.request", side_effect=provider):
                run(corpus, output)
            report = json.loads(output.read_text())
            self.assertTrue(report["complete"])
            self.assertTrue(report["passed"])
            self.assertEqual(16, len(report["records"]))
            self.assertEqual("UNMEASURED", report["hostCost"])
            with self.assertRaises(ValueError):
                run(corpus, output)

    def test_inference_failure_persists_incomplete_report_and_raises(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "report.json"
            corpus = self.fixture(directory)
            with patch("benchmark_local_slm.request", side_effect=TimeoutError("test timeout")):
                with self.assertRaises(TimeoutError):
                    run(corpus, output)
            report = json.loads(output.read_text())
            self.assertFalse(report["complete"])
            self.assertFalse(report["passed"])
            self.assertEqual("TimeoutError", report["failureType"])

    def test_unknown_model_cannot_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "report.json"
            with patch("benchmark_local_slm.request", return_value={"models": []}):
                with self.assertRaises(ValueError):
                    run(self.fixture(directory), output)
            self.assertFalse(json.loads(output.read_text())["passed"])


if __name__ == "__main__":
    unittest.main()
