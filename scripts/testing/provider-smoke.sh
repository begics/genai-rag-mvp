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
browser_path=$(NODE_PATH="$root/tests/promptfoo/node_modules" node -e \
  'process.stdout.write(require("playwright").chromium.executablePath())')
if [ ! -x "$browser_path" ]; then
  node_major=$(node -p 'process.versions.node.split(".")[0]')
  if [ "$node_major" -ge 26 ]; then
    echo "Using Node 24 to install Chromium for compatibility with the pinned Playwright version."
    PLAYWRIGHT_CLI="$root/tests/promptfoo/node_modules/playwright/cli.js" \
      npx --yes --package=node@24 -c 'node "$PLAYWRIGHT_CLI" install chromium'
  else
    npm --prefix tests/promptfoo exec -- playwright install chromium
  fi
fi

echo "Running one bounded provider smoke pass."
NODE_PATH="$root/tests/promptfoo/node_modules" node scripts/testing/provider-smoke.cjs
