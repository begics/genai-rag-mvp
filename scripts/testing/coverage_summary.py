"""Print line and branch coverage of every Maven module from its JaCoCo CSV report as a Markdown table."""
from pathlib import Path
import csv
import sys


def module_coverage(report):
    lines = branches = covered_lines = covered_branches = 0
    with open(report, newline="") as handle:
        for row in csv.DictReader(handle):
            covered_lines += int(row["LINE_COVERED"])
            lines += int(row["LINE_COVERED"]) + int(row["LINE_MISSED"])
            covered_branches += int(row["BRANCH_COVERED"])
            branches += int(row["BRANCH_COVERED"]) + int(row["BRANCH_MISSED"])
    return covered_lines, lines, covered_branches, branches


def percent(covered, total):
    return f"{100 * covered / total:.2f} %" if total else "n/a"


def summarize(root):
    reports = sorted(Path(root).glob("**/target/site/jacoco/jacoco.csv"))
    if not reports:
        return "## Coverage\n\nNo coverage report was produced.\n"
    rows = ["## Coverage", "", "| Module | Lines | Branches |", "| --- | ---: | ---: |"]
    for report in reports:
        module = report.parents[3].relative_to(root).as_posix()
        covered_lines, lines, covered_branches, branches = module_coverage(report)
        rows.append(f"| {module} | {percent(covered_lines, lines)} of {lines} | "
                    f"{percent(covered_branches, branches)} of {branches} |")
    return "\n".join(rows) + "\n"


if __name__ == "__main__":
    print(summarize(Path(sys.argv[1] if len(sys.argv) > 1 else ".")))
