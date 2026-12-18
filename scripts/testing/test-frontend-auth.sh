#!/bin/sh
set -eu

cd "$(git rev-parse --show-toplevel)"
# FRONTEND_DOCKERFILE picks the image; LIBRARY_FOR_SIGNED_IN is what a signed-in user without full access gets for
# /files: the classic client keeps it administrator-only (403), the Next client opens its Library to them (200).
dockerfile=${FRONTEND_DOCKERFILE:-frontend-service/Dockerfile}
library=${LIBRARY_FOR_SIGNED_IN:-403}
network="rag-frontend-auth-$$"
backend="rag-frontend-auth-backend-$$"
frontend="rag-frontend-auth-proxy-$$"
image="rag-frontend-auth-test-$$:local"
cleanup() {
  docker rm -f "$frontend" "$backend" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  docker image rm "$image" >/dev/null 2>&1 || true
}
trap cleanup EXIT HUP INT TERM

docker build -q -f "$dockerfile" -t "$image" . >/dev/null
docker network create "$network" >/dev/null
docker run -d --name "$backend" --network "$network" \
  --network-alias rag-service --network-alias security-service \
  -v "$PWD/scripts/testing/frontend-auth-stub.py:/stub.py:ro" \
  python:3.13-alpine python /stub.py >/dev/null
docker run -d --name "$frontend" --network "$network" -p 127.0.0.1::8080 "$image" >/dev/null
port=$(docker port "$frontend" 8080/tcp | sed 's/.*://')
base="http://127.0.0.1:$port"

attempt=0
until [ "$(curl -sS -o /dev/null -w '%{http_code}' "$base/" 2>/dev/null || true)" = 302 ]; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 20 ]; then
    echo "Frontend or stub backend did not become ready" >&2
    docker logs "$frontend" >&2
    docker logs "$backend" >&2
    exit 1
  fi
  sleep 1
done

check_status() {
  expected=$1
  shift
  actual=$(curl -sS -o /dev/null -w '%{http_code}' "$@")
  if [ "$actual" != "$expected" ]; then
    echo "Expected HTTP $expected, got $actual: $*" >&2
    docker logs "$frontend" >&2
    docker logs "$backend" >&2
    exit 1
  fi
}

for path in / /assistant /index.html /files /files.html /ops /ops.html; do
  check_status 302 "$base$path"
  check_status 200 -H 'Cookie: session=valid' "$base$path"
done
for path in / /assistant /index.html; do
  check_status 200 -H 'Cookie: session=limited' "$base$path"
done
for path in /files /files.html '/%66iles.html' '/./files.html'; do
  check_status "$library" --path-as-is -H 'Cookie: session=limited' "$base$path"
done
for path in /ops /ops.html '/%6fps.html' '//ops.html'; do
  check_status 403 --path-as-is -H 'Cookie: session=limited' "$base$path"
done
denied=$(curl -sS -H 'Cookie: session=limited' "$base/ops")
echo "$denied" | grep -q '<h1>Access denied</h1>' || exit 1
for pair in 'assistant:assistant' 'index.html:assistant' 'files:files' 'ops:ops'; do
  path=${pair%:*}
  destination=${pair#*:}
  headers=$(curl -sS -D - -o /dev/null "$base/$path")
  echo "$headers" | grep -qi "^Location: /sign-in?returnTo=$destination" || exit 1
done
check_status 200 "$base/login-failed.html"
check_status 200 "$base/access-denied.html"
check_status 200 "$base/offline.html"
check_status 404 "$base/index.html.gz"
check_status 404 "$base/demo.js"
check_status 404 -H 'Cookie: session=valid' "$base/case-comparison.html"
check_status 404 "$base/files-compare.js"
check_status 200 -H 'Cookie: session=valid' "$base/how-it-works"
check_status 200 -H 'Cookie: session=valid' "$base/how-it-works.html"
for path in /demo.html /case-invoice.html /case-answers.html /technical-workflow.html; do
  check_status 404 -H 'Cookie: session=valid' "$base$path"
done
check_status 302 "$base/sign-in?returnTo=assistant"
html=$(curl -fsS -H 'Cookie: session=valid' "$base/")
printf '%s' "$html" | grep 'Ask your documents.' >/dev/null || exit 1
headers=$(curl -sS -D - -o /dev/null -H 'Cookie: session=valid' "$base/index.html")
echo "$headers" | grep -qi '^Cache-Control: no-store' || exit 1
docker stop "$backend" >/dev/null
check_status 500 -H 'Cookie: session=valid' "$base/assistant"
echo "Nginx authentication routing and fail-closed checks passed for $dockerfile."
