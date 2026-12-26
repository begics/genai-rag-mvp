#!/bin/sh
# Runs live evaluation suites against an already-running Infomaniak environment.
# May make paid Infomaniak calls. Deploy separately with the matching deploy script.
# Run a subset with RAG_LIVE_SUITES="rag-live agent-live".
# Opt into paired-fairness-live separately; it indexes and queries only synthetic matched pairs.
# Opt into name-fairness-live separately (RQ3); it asks 138 questions, 120 of them about 60 invented people.
# Opt into ablation-live separately and set RAG_EVALUATION_ABLATION_ARM in the evaluation deployment.
# Opt into injection-live separately (RQ3); it asks the injection sets RAG_INJECTION_REPEATS times (default 5).
# Opt into mcp-live separately; it exercises /api/mcp over JSON-RPC 2.0 on a synthetic test subset.
# Opt into fedlex-live separately; it imports SR 235.1 from the real Fedlex and asks about it.
# Explicitly set RAG_CONFIRM_PAID_EVALUATION=YES to authorize provider calls.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)  # not git: VM release folders have no .git
cd "$root"

env_file=${RAG_LIVE_ENV_FILE:-.env.dev_test_2}
suites=${RAG_LIVE_SUITES:-test-users rag-live agent-live corrective-live extraction-live browser-live}
requires_paid_consent=0
for suite in $suites; do
  if ! dry_run=$(sh scripts/testing/test.sh eval --dry-run "$suite"); then
    echo "Could not validate live evaluation suite: $suite" >&2
    exit 2
  fi
  case "$dry_run" in
    *"Cost category: PAID"*) requires_paid_consent=1 ;;
  esac
done

if [ "$requires_paid_consent" -eq 1 ] && [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
  echo "Refusing paid provider evaluations without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
  exit 2
fi

for file in .env "$env_file"; do
  if [ ! -f "$file" ]; then
    echo "Required ignored environment file is missing: $file" >&2
    exit 1
  fi
done

echo "Using the existing deployment configured by $env_file; this script will not deploy or tear it down."

# On macOS, keep the machine from idle-sleeping while the suites run: on 2026-12-24 a Mac running dev_test_2 went into
# maintenance sleep mid-run, one provider call took the 968 s of sleep and the next one failed after waking.
if command -v caffeinate >/dev/null 2>&1; then
  caffeinate -i -w $$ &
fi

RAG_USAGE_RUN_ID=${RAG_USAGE_RUN_ID:-$(uuidgen | tr '[:upper:]' '[:lower:]')}
export RAG_USAGE_RUN_ID
logs=$(mktemp -d "${TMPDIR:-/tmp}/rag-live-gate.XXXXXX")
results=""
failed=0
for suite in $suites; do
  echo "Running $suite ..."
  started=$(date +%s)
  # The application URL comes from RAG_APP_URL in the selected environment file.
  if RAG_EVAL_ENV_FILE="$env_file" sh scripts/testing/test.sh eval "$suite" >"$logs/$suite.log" 2>&1; then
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
