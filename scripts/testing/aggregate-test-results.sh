#!/bin/sh
# Aggregate surefire test results across all modules into a single summary JSON.
# Usage: sh scripts/testing/aggregate-test-results.sh [output.json]
#
# Parses all target/surefire-reports/*.xml files and produces:
#   tests/results/summary.json with per-module test counts, failures, errors, and duration.
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

output="${1:-tests/results/summary.json}"
output_dir=$(dirname "$output")
mkdir -p "$output_dir"

python3 - "$output" << 'PYEOF'
import json
import glob
import os
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

output_path = os.environ.get("OUTPUT_PATH", "tests/results/summary.json")
root = os.environ.get("ROOT", ".")

summary = {
    "generatedAt": datetime.now(timezone.utc).isoformat(),
    "modules": {},
    "totals": {
        "tests": 0,
        "failures": 0,
        "errors": 0,
        "skipped": 0,
        "durationSeconds": 0.0,
    },
}

# Find all surefire report XML files
report_files = glob.glob(os.path.join(root, "**", "target", "surefire-reports", "TEST-*.xml"), recursive=True)

for report_file in sorted(report_files):
    # Derive module name from path: .../module-name/target/...
    parts = report_file.split(os.sep)
    module_name = "unknown"
    for i, part in enumerate(parts):
        if part == "target" and i > 0:
            module_name = parts[i - 1]
            break

    try:
        tree = ET.parse(report_file)
        root_elem = tree.getroot()

        tests = int(root_elem.get("tests", "0"))
        failures = int(root_elem.get("failures", "0"))
        errors = int(root_elem.get("errors", "0"))
        skipped = int(root_elem.get("skipped", "0"))
        duration = float(root_elem.get("time", "0"))

        # Test class name from filename (TEST-ClassName.xml -> ClassName)
        filename = os.path.basename(report_file)
        class_name = filename.replace("TEST-", "").replace(".xml", "")

        if module_name not in summary["modules"]:
            summary["modules"][module_name] = {
                "tests": 0,
                "failures": 0,
                "errors": 0,
                "skipped": 0,
                "durationSeconds": 0.0,
                "classes": [],
            }

        mod = summary["modules"][module_name]
        mod["tests"] += tests
        mod["failures"] += failures
        mod["errors"] += errors
        mod["skipped"] += skipped
        mod["durationSeconds"] += duration
        mod["classes"].append({
            "class": class_name,
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "durationSeconds": duration,
        })

        summary["totals"]["tests"] += tests
        summary["totals"]["failures"] += failures
        summary["totals"]["errors"] += errors
        summary["totals"]["skipped"] += skipped
        summary["totals"]["durationSeconds"] += duration

    except Exception as e:
        print(f"Warning: could not parse {report_file}: {e}", file=sys.stderr)

import sys
with open(output_path, "w") as f:
    json.dump(summary, f, indent=2)
    f.write("\n")

print(f"Aggregated {len(report_files)} test reports into {output_path}")
print(f"Total: {summary['totals']['tests']} tests, "
      f"{summary['totals']['failures']} failures, "
      f"{summary['totals']['errors']} errors, "
      f"{summary['totals']['skipped']} skipped")
PYEOF

echo "Test results aggregated to $output"