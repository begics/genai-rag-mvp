#!/bin/sh
# Builds and starts the loopback-only integration_test stack on the integration VM.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)  # not git: VM release folders have no .git
cd "$root"

for file in .env .env.integration_test; do
  if [ ! -f "$file" ]; then
    echo "Required ignored environment file is missing: $file" >&2
    exit 1
  fi
done

export RAG_GUARDRAILS_DENIED_TOPICS="${RAG_GUARDRAILS_DENIED_TOPICS-synthetic blocked marker}"
export RAG_TRACING_SAMPLING_PROBABILITY="${RAG_TRACING_SAMPLING_PROBABILITY-0}"

docker compose --profile ragas --env-file .env --env-file .env.integration_test \
  -f compose.yaml -f compose.integration_test.yaml up -d --build --wait --wait-timeout 1200 "$@"

app_url=$(awk -F= '$1 == "RAG_APP_URL" {sub(/^[^=]*=/, ""); print; exit}' .env.integration_test)
echo "integration_test is running at ${app_url:-https://app.localhost:4443}"
