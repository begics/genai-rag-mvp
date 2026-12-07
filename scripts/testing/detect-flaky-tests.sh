#!/bin/sh
# Detect flaky tests by running the default test suite N times and comparing results.
# Usage: sh scripts/testing/detect-flaky-tests.sh [runs=3]
#
# Runs `./mvnw -B test` the specified number of times and reports any test class
# that passes in some runs and fails in others.
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

runs="${1:-3}"
flaky_report="tests/results/flaky-tests.json"
mkdir -p tests/results

pass_counts_file=$(mktemp)
fail_counts_file=$(mktemp)
trap 'rm -f "$pass_counts_file" "$fail_counts_file"' EXIT

: > "$pass_counts_file"
: > "$fail_counts_file"

echo "Running test suite $runs times to detect flaky tests..."

for i in $(seq 1 "$runs"); do
  echo "=== Run $i / $runs ==="
  ./mvnw -B test > "/tmp/flaky-run-$i.log" 2>&1 || true

  # Parse surefire reports for failures
  find . -path "*/target/surefire-reports/*.txt" -newer /tmp/flaky-run-$i.log 2>/dev/null | while read -r report; do
    if grep -q "FAILURE\|ERROR" "$report" 2>/dev/null; then
      class=$(basename "$report" .txt)
      echo "$class" >> "$fail_counts_file"
    else
      class=$(basename "$report" .txt)
      echo "$class" >> "$pass_counts_file"
    fi
  done
done

python3 - "$pass_counts_file" "$fail_counts_file" "$flaky_report" "$runs" << 'PYEOF'
import json
import sys
from collections import Counter

pass_file = sys.argv[1]
fail_file = sys.argv[2]
output = sys.argv[3]
total_runs = int(sys.argv[4])

pass_counts = Counter()
fail_counts = Counter()

with open(pass_file) as f:
    for line in f:
        line = line.strip()
        if line:
            pass_counts[line] += 1

with open(fail_file) as f:
    for line in f:
        line = line.strip()
        if line:
            fail_counts[line] += 1

flaky = {}
all_classes = set(pass_counts.keys()) | set(fail_counts.keys())

for cls in all_classes:
    p = pass_counts.get(cls, 0)
    fl = fail_counts.get(cls, 0)
    if p > 0 and fl > 0:
        flaky[cls] = {
            "passedRuns": p,
            "failedRuns": fl,
            "totalRuns": p + fl,
        }

result = {
    "totalRuns": total_runs,
    "flakyTests": flaky,
    "flakyCount": len(flaky),
}

with open(output, "w") as f:
    json.dump(result, f, indent=2)
    f.write("\n")

if flaky:
    print(f"DETECTED {len(flaky)} flaky test(s):")
    for cls, info in flaky.items():
        print(f"  {cls}: passed {info['passedRuns']}/{info['totalRuns']}, failed {info['failedRuns']}/{info['totalRuns']}")
    sys.exit(1)
else:
    print("No flaky tests detected.")
    sys.exit(0)
PYEOF

echo "Flaky test report written to $flaky_report"