#!/bin/sh
# Builds and starts the local dev_test_2 stack: Infomaniak for every model call, no local model.
# Extra arguments are passed to `docker compose up`.
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

for file in .env .env.dev_test_2; do
  if [ ! -f "$file" ]; then
    echo "Required ignored environment file is missing: $file" >&2
    exit 1
  fi
done

# Another local Compose project may bind the same loopback ports.
other=$(docker compose --env-file .env -f compose.yaml ps -q 2>/dev/null | head -n 1)
if [ -n "$other" ]; then
  project=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "$other")
  echo "The $project stack is running and uses the same ports. Stop it first:" >&2
  echo "  docker compose -p $project stop" >&2
  exit 1
fi

# PDF, Office and image conversion goes through extractor-service; set EXTRACTOR_BASE_URL= (empty)
# to call Docling directly instead.
export EXTRACTOR_BASE_URL="${EXTRACTOR_BASE_URL-http://extractor-service:8080}"
# The marker the agent-live guardrail check asks about.
export RAG_GUARDRAILS_DENIED_TOPICS="${RAG_GUARDRAILS_DENIED_TOPICS-synthetic blocked marker}"
# This stack has no Langfuse to receive traces; sampling nothing avoids a failed export every few seconds.
export RAG_TRACING_SAMPLING_PROBABILITY="${RAG_TRACING_SAMPLING_PROBABILITY-0}"

docker compose --env-file .env --env-file .env.dev_test_2 --profile docling \
  -f compose.yaml -f compose.dev_test_2.yaml up -d --build --wait --wait-timeout 1200 "$@"

app_url=$(awk -F= '$1 == "RAG_APP_URL" {sub(/^[^=]*=/, ""); print; exit}' .env.dev_test_2)
echo "dev_test_2 is running at ${app_url:-https://app.localhost}"
