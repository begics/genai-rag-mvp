#!/bin/sh
# Verifies an already-running dev_test_2 deployment without rebuilding or stopping it.
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

if [ "${1:-}" != "dev_test_2" ]; then
  echo "Usage: $0 dev_test_2" >&2
  exit 2
fi

for file in .env .env.dev_test_2; do
  if [ ! -f "$file" ]; then
    echo "Required ignored environment file is missing: $file" >&2
    exit 1
  fi
done

echo "Checking the running dev_test_2 application, Keycloak login, shared frontend session, and logout."
echo "This check does not deploy, rebuild, tear down, or call a model provider."
RAG_EVAL_ENV_FILE=.env.dev_test_2 sh scripts/testing/test.sh eval test-users