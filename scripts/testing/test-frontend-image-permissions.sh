#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
tmpdir=$(mktemp -d "${TMPDIR:-/tmp}/rag-frontend-permissions.XXXXXXXX")
network="rag-frontend-permissions-$$"
backend="rag-frontend-permissions-backend-$$"
image="rag-frontend-permissions-$$:local"
cleanup() {
  docker rm -f "$backend" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  docker image rm "$image" >/dev/null 2>&1 || true
  rm -rf -- "$tmpdir"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

cp -R "$root/frontend-service" "$tmpdir/frontend-service"
find "$tmpdir/frontend-service" -type d -exec chmod 700 {} +
find "$tmpdir/frontend-service" -type f -exec chmod 600 {} +

docker build --quiet -t "$image" \
  -f "$tmpdir/frontend-service/Dockerfile" "$tmpdir"
docker network create "$network" >/dev/null
docker run -d --name "$backend" --network "$network" --network-alias rag-service --network-alias security-service \
  -v "$root/scripts/testing/frontend-auth-stub.py:/stub.py:ro" \
  python:3.13-alpine python /stub.py >/dev/null

attempt=0
until docker exec "$backend" python -c \
  'import urllib.request; urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:8080/security/me", headers={"Cookie": "session=valid"}), timeout=1)' \
  >/dev/null 2>&1; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 20 ]; then
    echo "Authentication stub did not become ready" >&2
    docker logs "$backend" >&2
    exit 1
  fi
  sleep 1
done

docker run --rm --network "$network" --entrypoint /bin/sh "$image" -ec '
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
    wget -q --header="Cookie: session=valid" -O /dev/null "http://127.0.0.1:8080/$path"
  done
  nginx -s quit
'
