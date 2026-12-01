#!/bin/sh
set -eu

# Pause or resume the local Langfuse stack to free Docker memory for
# memory-hungry local model inference (e.g. HSLU/RAGAS evaluations).
#
# Usage: scripts/local-development/langfuse.sh {pause|resume}

root=$(git rev-parse --show-toplevel)
cd "$root"

action=${1:-}
case "$action" in
  pause)
    echo "Stopping Langfuse to keep Docker memory available for local inference."
    docker compose --env-file .env --env-file .env.dev_test \
      --profile docling -f compose.yaml -f compose.langfuse.yaml \
      -f compose.dev_test.yaml stop langfuse-worker langfuse-web langfuse-clickhouse langfuse-redis langfuse-postgres
    ;;
  resume)
    echo "Restarting Langfuse."
    docker compose --env-file .env --env-file .env.dev_test \
      --profile docling -f compose.yaml -f compose.langfuse.yaml \
      -f compose.dev_test.yaml up -d --wait --wait-timeout 1200 langfuse-web langfuse-worker
    ;;
  *)
    echo "Usage: scripts/local-development/langfuse.sh {pause|resume}" >&2
    exit 1
    ;;
esac
