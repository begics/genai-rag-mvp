#!/bin/sh
set -eu

if ! command -v mkcert >/dev/null 2>&1; then
  echo "Install mkcert first (macOS: brew install mkcert), then rerun this script." >&2
  exit 1
fi

mkdir -p .local-certs
mkcert \
  -cert-file .local-certs/local.pem \
  -key-file .local-certs/local-key.pem \
  app.localhost auth.localhost
chmod 600 .local-certs/local-key.pem
mkcert -install

echo "Local HTTPS certificate created for app.localhost and auth.localhost."
