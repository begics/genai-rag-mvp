#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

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
if [ ! -x .venv-mlx-ragas/bin/mlx_lm.server ] || [ ! -d .mlx-ragas-cache ]; then
  echo "Set up the local MLX RAGAS evaluator with ./scripts/setup-mlx-ragas.sh first." >&2
  exit 1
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

langfuse_suspended=0
restore_langfuse() {
  if [ "$langfuse_suspended" -eq 1 ]; then
    compose_dev_test up -d --wait --wait-timeout 1200 langfuse-web langfuse-worker
    langfuse_suspended=0
  fi
}
trap restore_langfuse EXIT

echo "Running Java tests."
./mvnw -B test
./mvnw -B -Dtest=RagServiceLoadTest -Drag.load-tests=true test

echo "Installing pinned Node dependencies and running evaluation tests."
npm ci --no-audit --no-fund
npm run test:eval
npm install --no-save --package-lock=false --no-audit --no-fund playwright@1.56.1
npx playwright install chromium

echo "Validating the local dev_test Compose configuration."
compose_dev_test config --quiet

echo "Building and starting the local dev_test stack, including Docling."
compose_dev_test up -d --build --wait --wait-timeout 1200

echo "Running local RAG and browser evaluations; the agent evaluation runs in the optional paid GitHub live-test workflow."
npm run eval:rag:local

echo "Temporarily stopping Langfuse to keep Docker memory available for Docling and local RAGAS."
langfuse_suspended=1
compose_dev_test stop langfuse-worker langfuse-web langfuse-clickhouse langfuse-redis langfuse-postgres
npm run eval:rag:hslu:local
npm run eval:ragas:hslu:local
restore_langfuse
EXPECTED_CONTEXT_TOKENS=32768 node --env-file=.env scripts/ollama-context-browser-e2e.cjs
node --env-file=.env scripts/local-model-browser-e2e.cjs

echo "All local dev_test checks passed; the push may proceed."
