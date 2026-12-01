#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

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

printf '%s\n' "$changed_files" | grep -Eq '(^|/)src/main/|(^|/)pom\.xml$|^tests/promptfoo/|^scripts/.*\.mjs$|^scripts/.*\.sh$|^compose[^/]*\.yaml$|^platform-core/' \
  && tier=1

# Tier 2 deep suites, triggered only by the subsystem they exercise.
printf '%s\n' "$changed_files" | grep -Eq 'DoclingDocumentParser|S3DocumentReader|DocumentUploadService|IndexingJobWorker|model/.*Vision|model/.*Screening|ClamAv|rag-services/file-service/' \
  && deep_ingestion=true
printf '%s\n' "$changed_files" | grep -Eq 'RagService|JdbcDocumentStore|rerank|TextChunker|db/migration|prompt|rag-services/rag-service/|rag-services/shared-spring-common/' \
  && deep_rag=true
printf '%s\n' "$changed_files" | grep -Eq 'AgentService|AgentPlanner' \
  && deep_agent=true

echo "Selected pre-push Tier $tier (ingestion=$deep_ingestion rag=$deep_rag agent=$deep_agent)."

echo "Running Java tests (default suite, no Docker)."
./mvnw -B test

echo "Running the opt-in load regression (stubbed adapters, no network)."
./mvnw -B -Pload test

if [ -d tests/promptfoo/node_modules ] && [ -f tests/promptfoo/package-lock.json ] \
    && ! git diff --name-only "$base_sha" HEAD | grep -q '^tests/promptfoo/package-lock\.json$'; then
  echo "Using existing pinned Node dependencies."
else
  echo "Installing pinned Node dependencies."
  npm --prefix tests/promptfoo ci --no-audit --no-fund
fi
npm --prefix tests/promptfoo run test:eval

echo "Validating the local dev_test Compose configurations."
CLOUDFLARED_TUNNEL_TOKEN=dummy RAG_INTERNAL_SERVICE_TOKEN=dummy docker compose --env-file .env.example --env-file .env.dev_test.example \
  -f compose.yaml -f compose.langfuse.yaml -f compose.dev_test.yaml config --quiet
CLOUDFLARED_TUNNEL_TOKEN=dummy RAG_INTERNAL_SERVICE_TOKEN=dummy docker compose --env-file .env.example --env-file .env.preprod_test.example \
  -f compose.yaml -f compose.langfuse.yaml -f compose.preprod_test.yaml config --quiet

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
    --profile llama-reranker \
    -f compose.yaml \
    -f compose.langfuse.yaml \
    -f compose.dev_test.yaml \
    "$@"
}

echo "Building and starting the Tier 1 local dev_test stack."
compose_dev_test up -d --build --wait --wait-timeout 1200 || warn "Failed to start Tier 1 dev_test stack"

npm --prefix tests/promptfoo run eval:rag:local || warn "eval:rag:local failed"
npm --prefix tests/promptfoo install --no-save --package-lock=false --no-audit --no-fund playwright@1.56.1 || warn "playwright install failed"
npm --prefix tests/promptfoo exec -- playwright install chromium || warn "playwright chromium install failed"
NODE_PATH="$root/tests/promptfoo/node_modules" EXPECTED_CONTEXT_TOKENS=32768 node --env-file=.env scripts/testing/ollama-context-browser-e2e.cjs || warn "ollama-context-browser-e2e failed"
NODE_PATH="$root/tests/promptfoo/node_modules" node --env-file=.env scripts/testing/local-model-browser-e2e.cjs || warn "local-model-browser-e2e failed"

# Tier 2 deep suites, triggered only by the matching subsystem.
if [ "$deep_ingestion" = true ]; then
  echo "Running the HSLU ingestion evaluation (Docling)."
  docker compose --env-file .env --env-file .env.dev_test \
    --profile docling --profile llama-reranker \
    -f compose.yaml -f compose.langfuse.yaml \
    -f compose.dev_test.yaml up -d --build --wait --wait-timeout 1200 || warn "HSLU ingestion stack failed"
  npm --prefix tests/promptfoo run eval:rag:hslu:local || warn "eval:rag:hslu:local failed"
fi

if [ "$deep_rag" = true ]; then
  if [ ! -x .venv-mlx-ragas/bin/mlx_lm.server ] || [ ! -d .mlx-ragas-cache ]; then
    warn "MLX RAGAS evaluator not set up; skipping eval:ragas:hslu:local"
  else
    echo "Running the RAGAS evaluation (Langfuse paused to free memory)."
    sh scripts/local-development/langfuse.sh pause || warn "langfuse pause failed"
    npm --prefix tests/promptfoo run eval:ragas:hslu:local || warn "eval:ragas:hslu:local failed"
    sh scripts/local-development/langfuse.sh resume || warn "langfuse resume failed"
  fi
fi

if [ "$deep_agent" = true ]; then
  echo "Running the agent evaluation."
  npm --prefix tests/promptfoo run eval:agent:local || warn "eval:agent:local failed"
fi

if [ "$tier1_warnings" -eq 1 ]; then
  echo "Tier 1+ checks completed with warnings; push allowed."
  exit 2
fi

echo "All selected local dev_test checks passed; the push may proceed."
exit 0
