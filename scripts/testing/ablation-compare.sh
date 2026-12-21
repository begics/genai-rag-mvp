#!/bin/sh
# Compares the per-arm ablation reports (tests/rag-evaluation/target/ablation-*-report.json) with their usage
# reports (tests/results/usage). Makes no provider calls. Writes ablation-comparison.json and .md next to the reports.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)  # not git: VM release folders have no .git
cd "$root"

./mvnw -B -q -pl tests/rag-evaluation test-compile exec:java \
  -Dexec.mainClass=com.begics.ragevaluation.AblationComparison \
  -Dexec.classpathScope=test \
  -Dexec.args="${1:-$root/tests/rag-evaluation/target} ${2:-$root/tests/results/usage}"
