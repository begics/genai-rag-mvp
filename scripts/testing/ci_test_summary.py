"""Print aggregate Surefire and Failsafe outcomes without private test output or provider data."""
from pathlib import Path
import os
import xml.etree.ElementTree as ET


def summarize(root, since=0):
    totals = dict(tests=0, failures=0, errors=0, skipped=0)
    suites = []
    # Unit tests (*Test) report under surefire-reports, integration tests (*IT) under failsafe-reports.
    reports = [*root.glob("**/target/surefire-reports/TEST-*.xml"),
               *root.glob("**/target/failsafe-reports/TEST-*.xml")]
    for path in sorted(reports):
        if path.stat().st_mtime < since:
            continue
        suite = ET.parse(path).getroot()
        counts = {key: int(suite.get(key, "0")) for key in totals}
        for key, value in counts.items():
            totals[key] += value
        # File names are controlled by checked-in test classes, not server response bodies.
        name = path.name.removeprefix("TEST-").removesuffix(".xml")
        gate = any(test in name for test in (
            "P99EvaluationTest", "AbstentionEvaluationTest", "DojPdfGoldenCorpusTest",
            "HsluCasGoldenCorpusTest", "GoldenOperationsTest", "ReviewedSourceCorpusTest"))
        if counts["errors"] or counts["failures"] or gate:
            suites.append((name, counts))
    lines = ["## Test results", "",
             f"Tests: {totals['tests']} · failures: {totals['failures']} · "
             f"errors: {totals['errors']} · skipped: {totals['skipped']}", ""]
    if not totals["tests"]:
        lines.append("**No test results were produced. This is not a pass.**")
    for name, counts in suites:
        lines.append(f"- `{name}`: {counts['tests']} tests, {counts['failures']} failures, "
                     f"{counts['errors']} errors, {counts['skipped']} skipped")
    lines.extend(["", "Offline gate tests validate gate logic, not deployed model quality or live p99 latency.",
                  "Inspect the failed step logs for details. Private evaluation reports are kept out of CI summaries."])
    return "\n".join(lines)


if __name__ == "__main__":
    print(summarize(Path("."), float(os.environ.get("CI_TEST_START_EPOCH", "0"))))
