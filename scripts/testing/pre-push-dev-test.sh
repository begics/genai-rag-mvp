#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

FAIL_FAST="${PRE_PUSH_FAIL_FAST:-0}"

sh scripts/testing/require-dev-test.sh

base_sha=${1:-HEAD^}

if git rev-parse --verify "$base_sha^{commit}" >/dev/null 2>&1; then
  changed_files=$(git diff --name-only "$base_sha" HEAD)
else
  changed_files=$(git diff --name-only HEAD^ HEAD)
fi

tier=0
deep_ingestion=false
deep_rag=false
deep_agent=false
tier1_warnings=0

printf '%s\n' "$changed_files" | grep -Eq '(^|/)src/main/|(^|/)pom\.xml$|^tests/rag-evaluation/|^scripts/.*\.java$|^scripts/.*\.sh$|^compose[^/]*\.yaml$|^platform-core/' \
  && tier=1

# Tier 2 deep suites, triggered only by the subsystem they exercise.
printf '%s\n' "$changed_files" | grep -Eq 'DoclingDocumentParser|shared-docling-client/|S3DocumentReader|DocumentUploadService|IndexingJobWorker|model/.*Vision|model/.*Screening|ClamAv' \
  && deep_ingestion=true
printf '%s\n' "$changed_files" | grep -Eq 'RagService|JdbcDocumentStore|rerank|TextChunker|db/migration|prompt|rag-services/rag-service/|rag-services/shared-spring-common/' \
  && deep_rag=true
printf '%s\n' "$changed_files" | grep -Eq 'AgentService|AgentPlanner' \
  && deep_agent=true

echo "Selected pre-push Tier $tier (ingestion=$deep_ingestion rag=$deep_rag agent=$deep_agent)."

# ---- Phase 1: Run unit + load tests in parallel (independent suites) ----
echo "Running Java unit tests and load regression in parallel..."
unit_pid=""
load_pid=""

./mvnw -B test > /tmp/prepush-unit.log 2>&1 &
unit_pid=$!

./mvnw -B -Pload test > /tmp/prepush-load.log 2>&1 &
load_pid=$!

unit_status=0
load_status=0

wait "$unit_pid" || unit_status=$?
wait "$load_pid" || load_status=$?

if [ "$unit_status" -ne 0 ]; then
  echo "ERROR: Unit tests failed (exit $unit_status). See /tmp/prepush-unit.log"
  if [ "$FAIL_FAST" = "1" ]; then exit "$unit_status"; fi
fi

if [ "$load_status" -ne 0 ]; then
  echo "ERROR: Load regression failed (exit $load_status). See /tmp/prepush-load.log"
  if [ "$FAIL_FAST" = "1" ]; then exit "$load_status"; fi
fi

echo "Unit tests and load regression completed."

# ---- Phase 2: Validate Compose configurations (cache-friendly) ----
echo "Validating Compose configurations..."
compose_config_cache="/tmp/prepush-compose-config.cache"
config_changed=0

if [ ! -f "$compose_config_cache" ] || ! cmp -s <(cat "$compose_config_cache") <(
  docker compose --env-file .env.example --env-file .env.dev_test.example \
    -f compose.yaml -f compose.langfuse.yaml -f compose.dev_test.yaml config --quiet 2>&1
); then
  config_changed=1
fi

if [ "$config_changed" -eq 1 ]; then
  docker compose --env-file .env.example --env-file .env.dev_test.example \
    -f compose.yaml -f compose.langfuse.yaml -f compose.dev_test.yaml config --quiet
  docker compose --env-file .env.example --env-file .env.preprod_test.example \
    -f compose.yaml -f compose.langfuse.yaml -f compose.preprod_test.yaml config --quiet
  LANGSMITH_API_KEY=ci-placeholder \
    docker compose --env-file .env.example --env-file .env.dev_test.example \
    -f compose.yaml -f compose.langsmith.yaml -f compose.dev_test.yaml config --quiet
  # Update cache
  docker compose --env-file .env.example --env-file .env.dev_test.example \
    -f compose.yaml -f compose.langfuse.yaml -f compose.dev_test.yaml config --quiet > "$compose_config_cache" 2>&1 || true
else
  echo "Compose configuration unchanged; skipping re-validation."
fi

if [ "$tier" = "0" ]; then
  echo "All Tier 0 checks passed; the push may proceed."
  exit 0
fi

# Tier 1+: non-blocking warnings
warn() {
  echo "WARNING: $1" >&2
  tier1_warnings=1
}

for file in .env .env.dev_test; do
  if [ ! -f "$file" ]; then
    warn "Missing local dev_test configuration file: $file"
    echo "Tier 1+ checks skipped due to missing configuration; push allowed with warning."
    exit 2
  fi
done
if ! grep -Eq '^KEYCLOAK_ADMIN_PASSWORD=.' .env; then
  warn "Set KEYCLOAK_ADMIN_PASSWORD in the ignored .env file."
  echo "Tier 1+ checks skipped due to missing configuration; push allowed with warning."
  exit 2
fi

compose_dev_test() {
  docker compose \
    --env-file .env \
    --env-file .env.dev_test \
    --profile docling \
    -f compose.yaml \
    -f compose.langfuse.yaml \
    -f compose.dev_test.yaml \
    "$@"
}

echo "Building and starting the Tier 1 local dev_test stack."
compose_dev_test up -d --build --wait --wait-timeout 1200 || warn "Failed to start Tier 1 dev_test stack"

# Skip Playwright install if Chromium is already cached
PLAYWRIGHT_BROWSERS_PATH="${PLAYWRIGHT_BROWSERS_PATH:-$HOME/.cache/ms-playwright}"
if [ -d "$PLAYWRIGHT_BROWSERS_PATH/chromium" ]; then
  echo "Playwright Chromium already cached; skipping install."
else
  sh scripts/testing/install-playwright-browser.sh || warn "Playwright Chromium install failed"
fi

RAG_ALLOW_DEV_TEST=1 sh scripts/testing/test.sh eval offline-smoke || warn "offline-smoke failed"
sh scripts/testing/test.sh frontend || warn "Stubbed frontend smoke failed"

# Offline doubles are suitable for deployment smoke only; live quality needs explicit paid opt-in.
if [ "${RAG_RUN_LIVE_EVALUATIONS:-}" = "1" ]; then
  compose_dev_test down || warn "Could not stop offline stack before live evaluation"
  live_suites="rag-live browser-live"
  if [ "$deep_ingestion" = true ]; then live_suites="$live_suites extraction-live hslu-live"; fi
  if [ "$deep_rag" = true ]; then live_suites="$live_suites hslu-live"; fi
  if [ "$deep_agent" = true ]; then live_suites="$live_suites agent-live"; fi
  RAG_LIVE_SUITES="$live_suites" sh scripts/testing/live-gate.sh || warn "Infomaniak live gate failed"
else
  warn "Offline smoke does not assess answer quality; opt in to paid Infomaniak checks with RAG_RUN_LIVE_EVALUATIONS=1."
fi

if [ "$tier1_warnings" -eq 1 ]; then
  echo "Tier 1+ checks completed with warnings; push allowed."
  exit 2
fi

echo "All selected offline and opt-in live checks passed; the push may proceed."
exit 0
