#!/bin/sh
# Deploys dev_test_2 and runs every live evaluation suite against it, then prints a result table.
# Makes paid Infomaniak calls. Run a subset with RAG_LIVE_SUITES="rag-live agent-live".
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

sh scripts/local-development/deploy-dev-test-2.sh

suites=${RAG_LIVE_SUITES:-test-users rag-live agent-live extraction-live browser-live hslu-live}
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
