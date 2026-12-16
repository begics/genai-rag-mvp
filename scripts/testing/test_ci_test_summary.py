import tempfile
import os
import unittest
from pathlib import Path
from ci_test_summary import summarize


class SummaryTest(unittest.TestCase):
    def test_reports_all_corpus_and_operations_gates_without_model_pass_claims(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            reports = root / "module/target/surefire-reports"
            reports.mkdir(parents=True)
            for name in ("DojPdfGoldenCorpusTest", "HsluCasGoldenCorpusTest", "GoldenOperationsTest"):
                (reports / f"TEST-{name}.xml").write_text(
                    '<testsuite tests="1" failures="0" errors="0" skipped="0"/>')
            summary = summarize(root)
            for name in ("DojPdfGoldenCorpusTest", "HsluCasGoldenCorpusTest", "GoldenOperationsTest"):
                self.assertIn(name, summary)
            self.assertIn("not deployed model quality", summary)

    def test_excludes_stale_reports_from_prior_invocations(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            reports = root / "module/target/surefire-reports"
            reports.mkdir(parents=True)
            report = reports / "TEST-OldTest.xml"
            report.write_text('<testsuite tests="5" failures="1" errors="0" skipped="0"/>')
            os.utime(report, (1, 1))
            self.assertIn("Tests: 0", summarize(root, since=2))

    def test_counts_integration_test_reports_from_failsafe(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            unit = root / "module/target/surefire-reports"
            integration = root / "module/target/failsafe-reports"
            unit.mkdir(parents=True)
            integration.mkdir(parents=True)
            (unit / "TEST-StoreTest.xml").write_text(
                '<testsuite tests="3" failures="0" errors="0" skipped="0"/>')
            (integration / "TEST-StoreIT.xml").write_text(
                '<testsuite tests="2" failures="0" errors="1" skipped="0"/>')
            summary = summarize(root)
            self.assertIn("Tests: 5", summary)
            self.assertIn("`StoreIT`", summary)

    def test_no_reports_is_not_a_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertIn("not a pass", summarize(Path(directory)))

    def test_reports_counts_without_sensitive_failure_details(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            reports = root / "module/target/surefire-reports"
            reports.mkdir(parents=True)
            (reports / "TEST-P99EvaluationTest.xml").write_text(
                '<testsuite tests="5" failures="1" errors="0" skipped="0">'
                '<testcase><failure>private-token</failure></testcase></testsuite>')
            summary = summarize(root)
            self.assertIn("Tests: 5", summary)
            self.assertIn("1 failures", summary)
            self.assertNotIn("private-token", summary)


if __name__ == "__main__":
    unittest.main()
