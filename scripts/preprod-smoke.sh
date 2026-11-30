#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

for name in PREPROD_SMOKE_BASE_URL KEYCLOAK_ADMIN_USERNAME KEYCLOAK_ADMIN_PASSWORD; do
  if [ -z "$(printenv "$name" 2>/dev/null || true)" ]; then
    echo "Missing $name for the pre-production smoke run." >&2
    exit 1
  fi
done

echo "Installing Playwright for the manual pre-production smoke run."
npm install --no-save --package-lock=false --no-audit --no-fund playwright@1.56.1
npx playwright install chromium

echo "Running one paid pre-production smoke pass."
node scripts/preprod-smoke.cjs
