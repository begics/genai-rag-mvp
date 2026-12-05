#!/bin/sh
set -eu

if ! command -v mkcert >/dev/null 2>&1; then
  echo "Install mkcert first (macOS: brew install mkcert), then rerun this script." >&2
  exit 1
fi

mkdir -p platform-core/certs
mkcert \
  -cert-file platform-core/certs/local.pem \
  -key-file platform-core/certs/local-key.pem \
  app.localhost auth.localhost
cp "$(mkcert -CAROOT)/rootCA.pem" platform-core/certs/local-ca.pem
chmod 644 platform-core/certs/local-ca.pem
chmod 600 platform-core/certs/local-key.pem
mkcert -install

echo "Local HTTPS certificate created for app.localhost and auth.localhost."
