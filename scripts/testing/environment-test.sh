#!/bin/sh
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

cleanup() {
  status=$?
  trap - EXIT HUP INT TERM
  docker compose --env-file .env --env-file .env.dev_test_2 --profile docling \
    -f compose.yaml -f compose.dev_test_2.yaml down || true
  exit "$status"
}
trap cleanup EXIT HUP INT TERM

sh scripts/testing/live-gate.sh