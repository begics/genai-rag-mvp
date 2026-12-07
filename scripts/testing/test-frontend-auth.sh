#!/bin/sh
set -eu

cd "$(git rev-parse --show-toplevel)"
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

docker build -q -f frontend-service/Dockerfile -t "$image" . >/dev/null
docker network create "$network" >/dev/null
docker run -d --name "$backend" --network "$network" --network-alias rag-service \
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

for path in / /assistant /index.html /files /files.html /ops /ops.html \
    /how-it-works /how-it-works.html /demo.html /case-invoice.html \
    /case-answers.html /technical-workflow.html; do
  check_status 302 "$base$path"
  check_status 200 -H 'Cookie: session=valid' "$base$path"
done
for path in / /how-it-works /how-it-works.html /demo.html /case-invoice.html \
    /case-answers.html /technical-workflow.html; do
  check_status 200 -H 'Cookie: session=limited' "$base$path"
done
for path in /assistant /index.html /files /files.html /ops /ops.html; do
  check_status 403 -H 'Cookie: session=limited' "$base$path"
done
for path in '/%69ndex.html' '/%66iles.html' '/%6fps.html' '/./files.html' '//ops.html'; do
  check_status 403 --path-as-is -H 'Cookie: session=limited' "$base$path"
done
for pair in 'assistant:assistant' 'index.html:assistant' 'files:files' \
    'ops:ops' 'how-it-works:how-it-works' 'demo.html:how-it-works'; do
  path=${pair%:*}
  destination=${pair#*:}
  headers=$(curl -sS -D - -o /dev/null "$base/$path")
  echo "$headers" | grep -qi "^Location: /sign-in?returnTo=$destination" || exit 1
done
check_status 200 "$base/login-failed.html"
check_status 200 "$base/offline.html"
check_status 404 "$base/index.html.gz"
check_status 404 "$base/demo.js"
check_status 404 -H 'Cookie: session=valid' "$base/case-comparison.html"
check_status 404 "$base/files-compare.js"
check_status 302 "$base/sign-in?returnTo=assistant"
headers=$(curl -sS -D - -o /dev/null -H 'Host: ai-demo.begic.ch' "$base/")
echo "$headers" | grep -qi '^Location: https://ai-rag.begic.ch/' || exit 1
html=$(curl -fsS -H 'Cookie: session=valid' "$base/")
echo "$html" | grep -q 'Review an invoice without hunting for every detail' || exit 1
headers=$(curl -sS -D - -o /dev/null -H 'Cookie: session=valid' "$base/index.html")
echo "$headers" | grep -qi '^Cache-Control: no-store' || exit 1
docker stop "$backend" >/dev/null
check_status 500 -H 'Cookie: session=valid' "$base/assistant"
echo "Nginx authentication routing and fail-closed checks passed."
