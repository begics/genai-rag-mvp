import tempfile
import unittest
from pathlib import Path
from coverage_summary import summarize

HEADER = ("GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,"
          "LINE_MISSED,LINE_COVERED,COMPLEXITY_MISSED,COMPLEXITY_COVERED,METHOD_MISSED,METHOD_COVERED\n")


class CoverageSummaryTest(unittest.TestCase):
    def test_lists_every_module_with_its_line_and_branch_coverage(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for module, rows in {
                "rag-services/rag-service": ["g,p,A,0,0,1,3,2,8,0,0,0,0", "g,p,B,0,0,0,0,0,10,0,0,0,0"],
                "rag-services/shared-spring-common": ["g,p,C,0,0,0,0,5,5,0,0,0,0"],
            }.items():
                report = root / module / "target/site/jacoco/jacoco.csv"
                report.parent.mkdir(parents=True)
                report.write_text(HEADER + "\n".join(rows) + "\n")
            summary = summarize(root)
            self.assertIn("| rag-services/rag-service | 90.00 % of 20 | 75.00 % of 4 |", summary)
            self.assertIn("| rag-services/shared-spring-common | 50.00 % of 10 | n/a of 0 |", summary)

    def test_says_so_when_no_report_exists(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertIn("No coverage report was produced.", summarize(Path(directory)))


if __name__ == "__main__":
    unittest.main()
