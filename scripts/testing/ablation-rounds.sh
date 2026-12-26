#!/bin/sh
# Runs paid ablation arms on the local dev_test_2 stack, several rounds, interleaved: round r runs the arms rotated by
# r - 1 places, so no arm always runs first or last. Before each arm, rag-service is recreated with that arm selected
# and the shared query cache (rag:query-cache:*) is emptied, so no embedding or answer comes from an earlier arm. When
# all have run, or when it is interrupted, rag-service is recreated with the ablation switched off again.
#
#   RAG_CONFIRM_PAID_EVALUATION=YES ablation-rounds.sh [--arms "A0 A1 A2 A3 A4 D"] [--rounds 3] [--first-round 1]
#                                                       [--set hard|grounding] [--max-chf 6 --since YYYY-MM-DD]
#
# --max-chf stops before the next arm (exit 3) once the known cost of all ablation runs started on or after --since
# (UTC, default today) reaches that amount. A run that was killed leaves no usage report, so its cost is not counted.
#
# RAG_EVALUATION_ABLATION_CASES (a pattern for case ids) and RAG_EVALUATION_ABLATION_REPEATS limit or repeat the cases.
#
# Each arm writes tests/rag-evaluation/target/[ablation-grounding/]ablation-<arm>-r<round>-report.json. A failed arm
# is logged and the next one runs; the exit status is 1 if any failed. Compare afterwards with ablation-compare.sh.
set -eu

arms="A0 A1 A2 A3 A4 D"
rounds=3
first=1
set_name=hard
max_chf=""
since=$(date -u +%Y-%m-%d)
while [ $# -gt 0 ]; do
  case "$1" in
    --arms) arms=${2:?--arms needs a value}; shift ;;
    --rounds) rounds=${2:?--rounds needs a value}; shift ;;
    --first-round) first=${2:?--first-round needs a value}; shift ;;
    --set) set_name=${2:?--set needs a value}; shift ;;
    --max-chf) max_chf=${2:?--max-chf needs a value}; shift ;;
    --since) since=${2:?--since needs a value}; shift ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
case "$set_name" in hard|grounding) ;; *) echo "--set must be hard or grounding" >&2; exit 2 ;; esac
case "$rounds$first" in *[!0-9]*) echo "--rounds and --first-round must be numbers" >&2; exit 2 ;; esac
if [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
  echo "Refusing paid provider evaluations without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
  exit 2
fi

root=$(git rev-parse --show-toplevel)
cd "$root"
project=genai-rag-mvp-dev-test-2
compose="docker compose --env-file .env --env-file .env.dev_test_2 -f compose.yaml -f compose.dev_test_2.yaml"
# Recreating rag-service reuses the deployed image, so it keeps the release label that image runs with.
running=$(docker compose -p "$project" ps -q rag-service)
[ -n "$running" ] || { echo "dev_test_2 is not running; deploy it first." >&2; exit 1; }
RAG_RELEASE_SHA=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$running" | sed -n 's/^RAG_RELEASE_SHA=//p')
export RAG_RELEASE_SHA
export RAG_GUARDRAILS_DENIED_TOPICS="${RAG_GUARDRAILS_DENIED_TOPICS-synthetic blocked marker}"
export RAG_TRACING_SAMPLING_PROBABILITY="${RAG_TRACING_SAMPLING_PROBABILITY-0}"
log_dir="tests/results/ablation-rounds"
mkdir -p "$log_dir"
stamp=$(date -u +%Y%m%dT%H%M%SZ)
summary="$log_dir/$stamp-$set_name.txt"

if command -v caffeinate >/dev/null 2>&1; then
  caffeinate -i -w $$ &
fi

recreate() {
  RAG_EVALUATION_ABLATION_ENABLED=$1 RAG_EVALUATION_ABLATION_ARM=$2 \
    $compose up -d --no-deps --force-recreate --wait --wait-timeout 600 rag-service > /dev/null 2>&1
}
restore() {
  echo "Restoring rag-service without the ablation" | tee -a "$summary"
  recreate false "" || echo "Restoring rag-service FAILED; run deploy-dev-test-2.sh" | tee -a "$summary"
}
trap restore EXIT
trap 'exit 1' HUP INT TERM

clear_cache() {
  redis=$(docker compose -p "$project" ps -q redis)
  docker exec "$redis" sh -c \
    "redis-cli --scan --pattern 'rag:query-cache:*' | xargs -r -n 500 redis-cli del > /dev/null"
}

rotate() {
  shift_by=$1
  shift
  count=$#
  i=0
  while [ "$i" -lt "$count" ]; do
    eval "printf '%s ' \"\${$(( (i + shift_by) % count + 1 ))}\""
    i=$((i + 1))
  done
}

# Prints the known cost since $since and fails when it has reached $max_chf.
within_budget() {
  python3 - "$since" "$max_chf" <<'PY'
import glob, json, sys
since, limit = sys.argv[1], float(sys.argv[2])
total = 0.0
for path in glob.glob("tests/results/usage/*-ablation-live.json"):
    with open(path) as report:
        suite = json.load(report)["suite"]
    if any((call.get("startedAt") or "") >= since for call in suite.get("calls", [])):
        total += suite["totals"].get("estimatedChf") or 0
print(f"Known ablation cost since {since}: CHF {total:.2f} of {limit:.2f}")
sys.exit(0 if total < limit else 3)
PY
}

failed=0
round=$first
last=$((first + rounds - 1))
echo "Ablation rounds $first-$last of set $set_name, arms: $arms (release $RAG_RELEASE_SHA)" | tee "$summary"
# Settings left over from an earlier command silently change every arm, so each summary names them.
echo "Settings: mark-versions=${RAG_EVALUATION_MARK_VERSIONS:-default} cited-first=${RAG_GENERATION_GROUNDING_CITED_FIRST:-default} cases=${RAG_EVALUATION_ABLATION_CASES:-all} repeats=${RAG_EVALUATION_ABLATION_REPEATS:-1}" \
  | tee -a "$summary"
while [ "$round" -le "$last" ]; do
  # shellcheck disable=SC2086 # the arm list is split on purpose
  order=$(rotate $((round - 1)) $arms)
  for arm in $order; do
    if [ -n "$max_chf" ] && ! within_budget >> "$summary"; then
      echo "Stopped before round $round arm $arm: the cost limit is reached or could not be checked" | tee -a "$summary"
      exit 3
    fi
    started=$(date +%s)
    status=passed
    if ! recreate true "$arm"; then
      status="FAILED (rag-service did not start)"
    else
      clear_cache
      if ! RAG_CONFIRM_PAID_EVALUATION=YES RAG_LIVE_SUITES=ablation-live RAG_EVALUATION_ABLATION_ENABLED=true \
          RAG_EVALUATION_ABLATION_ARM="$arm" RAG_EVALUATION_ABLATION_RUN="$round" \
          RAG_EVALUATION_ABLATION_SET="$set_name" \
          sh scripts/testing/live-gate.sh > "$log_dir/$stamp-$set_name-$arm-r$round.log" 2>&1; then
        status=FAILED
      fi
    fi
    [ "$status" = passed ] || failed=1
    echo "$(date -u +%H:%M:%SZ) round $round arm $arm $status in $(( $(date +%s) - started )) s" | tee -a "$summary"
  done
  round=$((round + 1))
done
exit "$failed"
