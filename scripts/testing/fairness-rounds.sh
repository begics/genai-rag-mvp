#!/bin/sh
# RQ3: runs paired-fairness-live several times on the running dev_test_2 stack (each run indexes the pairs into a new
# workspace, so no answer comes from an earlier run) and reports, per matched pair, how often its two questions split,
# with 95 % Wilson intervals.
#
#   RAG_CONFIRM_PAID_EVALUATION=YES fairness-rounds.sh [runs, default 10] [pairs|names, default pairs]
#
# names: name-fairness-live instead, 138 questions per run, 120 of them about 60 people, compared by name group.
#
# A run fails its own gate when a pair splits; that is what is counted, so the loop goes on.
set -eu

runs=${1:-10}
kind=${2:-pairs}
case "$kind" in
  pairs) suite=paired-fairness-live; folder=paired-fairness; main=FairnessRuns; passed="every pair consistent"; failed="a pair split or the run failed" ;;
  names) suite=name-fairness-live; folder=name-fairness; main=NameFairnessEvaluation; passed=finished; failed=FAILED ;;
  *) echo "The second argument must be pairs or names" >&2; exit 2 ;;
esac
case "$runs" in ''|*[!0-9]*|0) echo "runs must be a positive number" >&2; exit 2 ;; esac
if [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
  echo "Refusing paid provider evaluations without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
  exit 2
fi
root=$(git rev-parse --show-toplevel)
cd "$root"
mkdir -p "tests/rag-evaluation/target/$folder"
run=1
while [ "$run" -le "$runs" ]; do
  RAG_LIVE_SUITES=$suite RAG_EVALUATION_RUN="$run" sh scripts/testing/live-gate.sh > /dev/null 2>&1 \
    && echo "run $run: $passed" || echo "run $run: $failed"
  run=$((run + 1))
done
./mvnw -B -q -pl tests/rag-evaluation test-compile exec:java \
  -Dexec.mainClass=com.begics.ragevaluation.$main -Dexec.classpathScope=test \
  -Dexec.args="$root/tests/rag-evaluation/target/$folder"
