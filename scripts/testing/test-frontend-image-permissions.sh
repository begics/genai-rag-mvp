#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
tmpdir=$(mktemp -d "${TMPDIR:-/tmp}/rag-frontend-permissions.XXXXXXXX")
trap 'rm -rf -- "$tmpdir"' EXIT
trap 'exit 1' HUP INT TERM

cp -R "$root/frontend-service" "$tmpdir/frontend-service"
find "$tmpdir/frontend-service" -type d -exec chmod 700 {} +
find "$tmpdir/frontend-service" -type f -exec chmod 600 {} +

docker build --quiet --iidfile "$tmpdir/image-id" \
  -f "$tmpdir/frontend-service/Dockerfile" "$tmpdir"
image=$(cat "$tmpdir/image-id")

docker run --rm --network none --entrypoint /bin/sh "$image" -ec '
  test "$(id -u)" -ne 0
  nginx -t
  find /usr/share/nginx/html -type d | while IFS= read -r dir; do
    test -r "$dir"
    test -x "$dir"
  done
  find /usr/share/nginx/html -type f | while IFS= read -r file; do
    test -r "$file"
  done
  nginx
  for path in index.html sw.js manifest.webmanifest; do
    wget -q -O /dev/null "http://127.0.0.1:8080/$path"
  done
  nginx -s quit
'
