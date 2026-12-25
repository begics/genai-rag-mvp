#!/bin/sh
# RQ2: fits the corrective thresholds on a development split of the ablation reports (arms A2, A3, R, D, H) and
# reports them on the held-out split, next to the configured 0.5 / 0.01. Makes no provider calls. Writes
# threshold-calibration.json and .md next to the reports.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)
cd "$root"

./mvnw -B -q -pl tests/rag-evaluation test-compile exec:java \
  -Dexec.mainClass=com.begics.ragevaluation.ThresholdCalibration \
  -Dexec.classpathScope=test \
  -Dexec.args="${1:-$root/tests/rag-evaluation/target}"
