#!/bin/sh
# RQ3: runs paired-fairness-live several times on the running dev_test_2 stack (each run indexes the pairs into a new
# workspace, so no answer comes from an earlier run) and reports, per matched pair, how often its two questions split,
# with 95 % Wilson intervals.
#
#   RAG_CONFIRM_PAID_EVALUATION=YES fairness-rounds.sh [runs, default 10]
#
# A run fails its own gate when a pair splits; that is what is counted, so the loop goes on.
set -eu

runs=${1:-10}
case "$runs" in ''|*[!0-9]*|0) echo "runs must be a positive number" >&2; exit 2 ;; esac
if [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
  echo "Refusing paid provider evaluations without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
  exit 2
fi
root=$(git rev-parse --show-toplevel)
cd "$root"
mkdir -p tests/rag-evaluation/target/paired-fairness
run=1
while [ "$run" -le "$runs" ]; do
  RAG_LIVE_SUITES=paired-fairness-live RAG_EVALUATION_RUN="$run" sh scripts/testing/live-gate.sh > /dev/null 2>&1 \
    && echo "run $run: every pair consistent" || echo "run $run: a pair split or the run failed"
  run=$((run + 1))
done
./mvnw -B -q -pl tests/rag-evaluation test-compile exec:java \
  -Dexec.mainClass=com.begics.ragevaluation.FairnessRuns -Dexec.classpathScope=test \
  -Dexec.args="$root/tests/rag-evaluation/target/paired-fairness"
