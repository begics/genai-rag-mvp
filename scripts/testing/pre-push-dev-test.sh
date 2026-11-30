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

printf '%s\n' "$changed_files" | grep -Eq '(^|/)src/main/|(^|/)pom\.xml$|^tests/promptfoo/|^scripts/.*\.mjs$|^scripts/.*\.sh$|^compose[^/]*\.yaml$|^platform-core/' \
  && tier=1

# Tier 2 deep suites, triggered only by the subsystem they exercise.
printf '%s\n' "$changed_files" | grep -Eq 'DoclingDocumentParser|S3DocumentReader|DocumentUploadService|IndexingJobWorker|model/.*Vision|model/.*Screening|ClamAv|rag-services/file-service/' \
  && deep_ingestion=true
printf '%s\n' "$changed_files" | grep -Eq 'RagService|JdbcDocumentStore|rerank|TextChunker|db/migration|prompt|rag-services/rag-service/' \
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

for file in .env .env.dev_test; do
  if [ ! -f "$file" ]; then
    echo "Missing local dev_test configuration file: $file" >&2
    exit 1
  fi
done
if ! grep -Eq '^KEYCLOAK_ADMIN_PASSWORD=.' .env; then
  echo "Set KEYCLOAK_ADMIN_PASSWORD in the ignored .env file." >&2
  exit 1
fi

compose_dev_test() {
  docker compose \
    --env-file .env \
    --env-file .env.dev_test \
    -f compose.yaml \
    -f compose.langfuse.yaml \
    -f compose.dev_test.yaml \
    "$@"
}

echo "Building and starting the Tier 1 local dev_test stack."
compose_dev_test up -d --build --wait --wait-timeout 1200

npm --prefix tests/promptfoo run eval:rag:local
npm --prefix tests/promptfoo install --no-save --package-lock=false --no-audit --no-fund playwright@1.56.1
npm --prefix tests/promptfoo exec -- playwright install chromium
NODE_PATH="$root/tests/promptfoo/node_modules" EXPECTED_CONTEXT_TOKENS=32768 node --env-file=.env scripts/testing/ollama-context-browser-e2e.cjs
NODE_PATH="$root/tests/promptfoo/node_modules" node --env-file=.env scripts/testing/local-model-browser-e2e.cjs

# Tier 2 deep suites, triggered only by the matching subsystem.
if [ "$deep_ingestion" = true ]; then
  echo "Running the HSLU ingestion evaluation (Docling)."
  docker compose --env-file .env --env-file .env.dev_test \
    --profile docling -f compose.yaml -f compose.langfuse.yaml \
    -f compose.dev_test.yaml up -d --build --wait --wait-timeout 1200
  npm --prefix tests/promptfoo run eval:rag:hslu:local
fi

if [ "$deep_rag" = true ]; then
  if [ ! -x .venv-mlx-ragas/bin/mlx_lm.server ] || [ ! -d .mlx-ragas-cache ]; then
    echo "Set up the local MLX RAGAS evaluator with ./scripts/local-models/setup-mlx-ragas.sh first." >&2
    exit 1
  fi
  echo "Running the RAGAS evaluation (Langfuse paused to free memory)."
  sh scripts/local-development/langfuse.sh pause
  npm --prefix tests/promptfoo run eval:ragas:hslu:local
  sh scripts/local-development/langfuse.sh resume
fi

if [ "$deep_agent" = true ]; then
  echo "Running the agent evaluation."
  npm --prefix tests/promptfoo run eval:agent:local
fi

echo "All selected local dev_test checks passed; the push may proceed."
