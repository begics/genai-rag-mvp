import csv
import io
import json
import subprocess
import sys
import unittest
from pathlib import Path

from pilot_scorecard import scorecard

EXAMPLE = Path(__file__).with_name("pilot_example.csv")
LEGACY = ("use_case task_id reviewer baseline_seconds baseline_outcome baseline_verifier "
          "baseline_cost_chf assisted_seconds assisted_outcome assisted_verifier "
          "assisted_cost_chf").split()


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
        self.assertEqual(eng["assisted"]["serious_errors"], {"yes": 1, "no": 2, "unknown": 0})
        self.assertEqual(eng["assisted"]["total_review_seconds"], 180)
        self.assertEqual(eng["assisted"]["total_review_minutes"], 3)
        self.assertEqual(eng["assisted"]["linked_runs"], 3)
        self.assertEqual(eng["baseline_only_accepted"], 1)
        self.assertEqual(eng["acceptance_rate_delta"], -1 / 3)
        self.assertNotIn("links", eng)
        self.assertNotIn(b"patch-01", output)
        doc = result["document"]
        self.assertEqual(doc["seconds_saved"], 160)
        arm = doc["assisted"]
        self.assertEqual(arm["outcomes"]["failed"], 1)
        self.assertEqual(arm["unpriced_runs"], 1)
        self.assertEqual(arm["known_cost_chf"], .05)
        self.assertIsNone(arm["total_cost_chf"])
        self.assertIsNone(arm["cost_per_accepted_chf"])
        self.assertEqual(doc["baseline"]["total_cost_chf"], 0)
        self.assertEqual(arm["cost_coverage"], 2 / 3)
        self.assertEqual(arm["review_coverage"], 2 / 3)
        self.assertEqual(arm["known_review_seconds"], 85)
        self.assertIsNone(arm["total_review_minutes"])
        self.assertEqual(arm["serious_errors"]["unknown"], 1)
        self.assertEqual(doc["assisted_only_accepted"], 1)
        self.assertEqual(doc["paired_outcomes"]["accepted"]["failed"], 1)

    def test_cli_links_are_opt_in_and_keep_arms_separate(self):
        output = subprocess.check_output(
            [sys.executable, str(EXAMPLE.with_name("pilot_scorecard.py")), "--include-links", str(EXAMPLE)]
        )
        links = json.loads(output)["document"]["links"]["answer-02"]
        self.assertEqual(links["baseline"], {"revision": "manual-v1", "trace_id": "b05"})
        self.assertEqual(links["assisted"], {"revision": "search-v2", "trace_id": None})
        self.assertNotIn(b"synthetic-C", output)

    def test_legacy_missing_observations_are_unknown(self):
        row = sample()
        arm = report({key: row[key] for key in LEGACY})["baseline"]
        self.assertEqual(arm["acceptance_rate"], 1)
        self.assertEqual(arm["serious_errors"], {"yes": 0, "no": 0, "unknown": 1})
        self.assertIsNone(arm["serious_error_rate"])
        self.assertIsNone(arm["serious_error_rate_ci95"])
        self.assertEqual(arm["accepted_without_serious_error"], 0)
        self.assertEqual(arm["accepted_unknown_serious_error"], 1)
        self.assertEqual(arm["review_coverage"], 0)
        self.assertIsNone(arm["known_review_seconds"])
        self.assertIsNone(arm["total_review_seconds"])
        self.assertEqual(arm["linked_runs"], 0)

    def test_independent_serious_errors_and_missing_data(self):
        rows = [sample(task_id=str(i), assisted_serious_error=flag, assisted_outcome=outcome)
                for i, (flag, outcome) in enumerate([
                    ("yes", "accepted"), ("no", "accepted"), ("", "accepted"),
                    ("unknown", "failed"), ("yes", "rejected")])]
        arm = report(*rows)["assisted"]
        self.assertEqual(arm["acceptance_rate"], 3 / 5)
        self.assertEqual(arm["serious_errors"], {"yes": 2, "no": 1, "unknown": 2})
        self.assertEqual(arm["serious_error_rate"], 2 / 3)
        self.assertAlmostEqual(arm["serious_error_rate_ci95"][0], 0.20766, places=5)
        self.assertEqual(arm["accepted_without_serious_error"], 1)
        self.assertEqual(arm["accepted_with_serious_error"], 1)
        self.assertEqual(arm["accepted_unknown_serious_error"], 1)
        self.assertEqual(arm["confirmed_success_rate"], 1 / 5)

    def test_partial_coverage_includes_zero_and_failed_runs(self):
        arm = report(sample(assisted_review_seconds="", assisted_cost_chf="", assisted_revision=""),
                     sample(task_id="b", assisted_review_seconds="0", assisted_cost_chf="0",
                            assisted_trace_id=""),
                     sample(task_id="c", assisted_review_seconds="30", assisted_outcome="failed",
                            assisted_cost_chf=".20", assisted_revision="r1", assisted_trace_id="t1")
                     )["assisted"]
        self.assertEqual(arm["linked_runs"], 1)
        self.assertEqual(arm["review_coverage"], 2 / 3)
        self.assertEqual(arm["known_review_seconds"], 30)
        self.assertIsNone(arm["total_review_seconds"])
        self.assertEqual(arm["known_cost_chf"], .2)
        self.assertEqual(arm["cost_coverage"], 2 / 3)
        self.assertIsNone(arm["total_cost_chf"])

    def test_paired_outcomes_and_uncertainty(self):
        outcomes = ("accepted", "rejected", "failed")
        rows = [sample(task_id=b+a, baseline_outcome=b, assisted_outcome=a)
                for b in outcomes for a in outcomes]
        result = report(*rows)
        self.assertEqual(result["paired_outcomes"], {b: dict.fromkeys(outcomes, 1) for b in outcomes})
        self.assertEqual(result["neither_accepted"], 4)
        self.assertEqual(result["acceptance_rate_delta"], 0)
        low, high = result["acceptance_rate_delta_ci95"]
        self.assertLess(low, 0)
        self.assertAlmostEqual(low, -high)
        single = report(sample(baseline_outcome="failed"))
        self.assertEqual(single["acceptance_rate_delta"], 1)
        self.assertAlmostEqual(single["acceptance_rate_delta_ci95"][0], -.6679884)
        self.assertEqual(single["acceptance_rate_delta_ci95"][1], 1)
        self.assertEqual(single["baseline"]["acceptance_rate_ci95"][0], 0)
        self.assertAlmostEqual(single["assisted"]["acceptance_rate_ci95"][0], .20655, places=5)

    def test_identical_marginals_distinguish_discordant_pairs(self):
        concordant = report(sample(), sample(task_id="b", baseline_outcome="failed",
                                             assisted_outcome="failed"))
        swapped = report(sample(baseline_outcome="failed"), sample(task_id="b", assisted_outcome="failed"))
        self.assertEqual(concordant["acceptance_rate_delta"], swapped["acceptance_rate_delta"])
        self.assertNotEqual(concordant["acceptance_rate_delta_ci95"], swapped["acceptance_rate_delta_ci95"])
        self.assertIsNone(swapped["mean_seconds_saved"])

    def test_optional_columns_and_strict_headers(self):
        row = sample()
        partial = {key: row[key] for key in LEGACY}
        partial["baseline_serious_error"] = "no"
        self.assertEqual(report(partial)["baseline"]["confirmed_success_rate"], 1)
        for extra in ("baseline_serious_error", "baseline_serious_errors"):
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, "columns"):
                scorecard(io.StringIO(",".join([*partial, extra]) + "\n"))
        for key, value in (("assisted_serious_error", "maybe"), ("baseline_review_seconds", "-1"),
                           ("assisted_review_seconds", "NaN")):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "line 2: invalid " + key):
                report(sample(**{key: value}))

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
