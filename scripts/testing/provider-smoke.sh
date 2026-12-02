#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

for name in RAG_SMOKE_BASE_URL RAG_PREPROD_SSH_TARGET RAG_PREPROD_REMOTE_DIR \
  KEYCLOAK_ADMIN_USERNAME KEYCLOAK_ADMIN_PASSWORD; do
  if [ -z "$(printenv "$name" 2>/dev/null || true)" ]; then
    echo "Missing required pre-production smoke setting: $name" >&2
    exit 1
  fi
done

sh scripts/testing/install-playwright-browser.sh

echo "Running one bounded provider smoke pass."
RAG_EVAL_BASE_URL="$RAG_SMOKE_BASE_URL" \
  RAG_EVAL_CLEANUP="${RAG_SMOKE_CLEANUP:-ssh}" \
  sh scripts/testing/test.sh eval preprod-smoke
