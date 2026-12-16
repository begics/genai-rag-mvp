#!/bin/sh
# Verifies an already-running dev_test_2 deployment without rebuilding or stopping it.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)  # not git: VM release folders have no .git
cd "$root"

environment=${1:-}
case "$environment" in
  dev_test_2) env_file=.env.dev_test_2 ;;
  integration_test) env_file=.env.integration_test ;;
  *)
    echo "Usage: $0 dev_test_2|integration_test" >&2
    exit 2
    ;;
esac

if [ ! -f .env ] || [ ! -f "$env_file" ]; then
  echo "Required ignored environment files are missing: .env and $env_file" >&2
  exit 2
fi

echo "Checking the running $environment application, Keycloak login, shared frontend session, and logout."
echo "This check does not deploy, rebuild, tear down, or call a model provider."
RAG_EVAL_ENV_FILE="$env_file" sh scripts/testing/test.sh eval test-users