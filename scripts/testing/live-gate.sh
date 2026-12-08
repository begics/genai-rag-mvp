#!/bin/sh
# Runs live evaluation suites against an already-running dev_test_2, then prints a result table.
# Makes paid Infomaniak calls. Deploy separately with deploy-dev-test-2.sh.
# Run a subset with RAG_LIVE_SUITES="rag-live agent-live".
# Explicitly set RAG_CONFIRM_PAID_EVALUATION=YES to authorize provider calls.
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

if [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
  echo "Refusing paid provider evaluations without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
  exit 2
fi

for file in .env .env.dev_test_2; do
  if [ ! -f "$file" ]; then
    echo "Required ignored environment file is missing: $file" >&2
    exit 1
  fi
done

echo "Using the existing dev_test_2 deployment; this script will not deploy or tear it down."

suites=${RAG_LIVE_SUITES:-test-users rag-live agent-live extraction-live browser-live}
RAG_USAGE_RUN_ID=${RAG_USAGE_RUN_ID:-$(uuidgen | tr '[:upper:]' '[:lower:]')}
export RAG_USAGE_RUN_ID
logs=$(mktemp -d "${TMPDIR:-/tmp}/rag-live-gate.XXXXXX")
results=""
failed=0
for suite in $suites; do
  echo "Running $suite ..."
  started=$(date +%s)
  # The application URL comes from RAG_APP_URL in .env.dev_test_2.
  if RAG_EVAL_ENV_FILE=.env.dev_test_2 sh scripts/testing/test.sh eval "$suite" >"$logs/$suite.log" 2>&1; then
    status=passed
  else
    status=FAILED
    failed=1
  fi
  if ! grep '^USAGE run=' "$logs/$suite.log"; then
    echo "Usage report unavailable for $suite" >&2
    failed=1
  fi
  results="$results$(printf '%-16s %-7s %4ss' "$suite" "$status" "$(($(date +%s) - started))")
"
done

echo
printf '%-16s %-7s %5s\n' "suite" "result" "time"
printf '%s' "$results"
if [ "$failed" -ne 0 ]; then
  echo "Logs of failed suites: $logs" >&2
  exit 1
fi
rm -rf "$logs"
