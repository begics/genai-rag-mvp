#!/bin/sh
set -eu

# Full local gate: runs the deep model-backed evaluation suites that are too
# slow for the mandatory pre-push gate. Run on demand with
# `npm --prefix tests/promptfoo run gate:full`
# or directly. Requires the local dev_test stack and the MLX RAGAS evaluator.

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

compose_dev_test() {
  docker compose \
    --env-file .env \
    --env-file .env.dev_test \
    -f compose.yaml \
    -f compose.dev_test.yaml \
    "$@"
}

echo "Building and starting the full local dev_test stack (Docling + Langfuse)."
docker compose --env-file .env --env-file .env.dev_test \
  --profile docling --profile llama-reranker \
  -f compose.yaml -f compose.langfuse.yaml \
  -f compose.dev_test.yaml up -d --build --wait --wait-timeout 1200

echo "Running the HSLU ingestion evaluation."
npm --prefix tests/promptfoo run eval:rag:hslu:local

if [ ! -x .venv-mlx-ragas/bin/mlx_lm.server ] || [ ! -d .mlx-ragas-cache ]; then
  echo "Set up the local MLX RAGAS evaluator with ./scripts/local-models/setup-mlx-ragas.sh first." >&2
  exit 1
fi

langfuse_suspended=0
restore_langfuse() {
  if [ "$langfuse_suspended" -eq 1 ]; then
    sh scripts/local-development/langfuse.sh resume
    langfuse_suspended=0
  fi
}
trap restore_langfuse EXIT

echo "Running the RAGAS evaluation (Langfuse paused to free memory)."
langfuse_suspended=1
sh scripts/local-development/langfuse.sh pause
npm --prefix tests/promptfoo run eval:ragas:hslu:local
restore_langfuse

echo "Running the agent evaluation."
npm --prefix tests/promptfoo run eval:agent:local

echo "All full-gate checks passed."
