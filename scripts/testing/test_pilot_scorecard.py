import csv
import io
import json
import subprocess
import sys
import unittest
from pathlib import Path

from pilot_scorecard import scorecard

EXAMPLE = Path(__file__).with_name("pilot_example.csv")


def sample(**changes):
    with EXAMPLE.open(encoding="utf-8", newline="") as stream:
        row = next(csv.DictReader(stream))
    row.update(changes)
    return row


def report(*rows):
    stream = io.StringIO()
    writer = csv.DictWriter(stream, fieldnames=rows[0])
    writer.writeheader()
    writer.writerows(rows)
    stream.seek(0)
    return scorecard(stream)["engineering"]


class PilotTests(unittest.TestCase):
    def test_cli_example(self):
        output = subprocess.check_output(
            [sys.executable, str(EXAMPLE.with_name("pilot_scorecard.py")), str(EXAMPLE)]
        )
        result = json.loads(output)
        eng = result["engineering"]
        self.assertEqual(eng["pairs"], 3)
        self.assertEqual(eng["both_accepted"], 2)
        self.assertEqual(eng["seconds_saved"], 210)
        self.assertEqual(eng["mean_seconds_saved"], 105)
        self.assertEqual(eng["assisted"]["cost_per_accepted_chf"], .115)
        doc = result["document"]
        self.assertEqual(doc["seconds_saved"], 160)
        arm = doc["assisted"]
        self.assertEqual(arm["outcomes"]["failed"], 1)
        self.assertEqual(arm["unpriced_runs"], 1)
        self.assertEqual(arm["known_cost_chf"], .05)
        self.assertIsNone(arm["total_cost_chf"])
        self.assertIsNone(arm["cost_per_accepted_chf"])
        self.assertEqual(doc["baseline"]["total_cost_chf"], 0)

    def test_verifier_pass_is_independent_of_review(self):
        result = report(sample(assisted_outcome="rejected"))
        self.assertIsNone(result["seconds_saved"])
        self.assertEqual(result["assisted"]["verifier"]["pass"], 1)
        self.assertEqual(result["assisted"]["acceptance_rate"], 0)
        self.assertIsNone(result["assisted"]["cost_per_accepted_chf"])

    def test_nearest_rank_includes_failures(self):
        rows = [sample(task_id=str(i), assisted_seconds=str(i)) for i in range(1, 21)]
        rows[18]["assisted_outcome"] = "failed"
        self.assertEqual(report(*rows)["assisted"]["p95_seconds"], 19)

    def test_invalid_pairs(self):
        for key, value in (("reviewer", " "), ("task_id", ""), ("use_case", "other"),
                           ("baseline_seconds", "NaN"), ("assisted_seconds", ""),
                           ("baseline_cost_chf", "-1"), ("assisted_cost_chf", "inf"),
                           ("baseline_outcome", "pass"), ("assisted_verifier", "accepted")):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, key):
                report(sample(**{key: value}))
        with self.assertRaisesRegex(ValueError, "duplicate"):
            report(sample(), sample())
        with self.assertRaisesRegex(ValueError, "columns"):
            scorecard(io.StringIO("task_id\n1\n"))


if __name__ == "__main__":
    unittest.main()
