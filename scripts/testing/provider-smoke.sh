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

if ! NODE_PATH="$root/tests/promptfoo/node_modules" node -e "require.resolve('playwright')" >/dev/null 2>&1; then
  echo "Installing Playwright for the provider smoke run."
  npm --prefix tests/promptfoo install --no-save --package-lock=false --no-audit --no-fund playwright@1.56.1
fi
npm --prefix tests/promptfoo exec -- playwright install chromium

echo "Running one bounded provider smoke pass."
NODE_PATH="$root/tests/promptfoo/node_modules" node scripts/testing/provider-smoke.cjs
