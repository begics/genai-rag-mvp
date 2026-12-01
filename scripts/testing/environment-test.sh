#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

environment=${1:-}
if [ -z "$environment" ]; then
  echo "Usage: $0 dev_test|dev_test_2|preprod_test|all" >&2
  exit 2
fi

dev_test_running=false
dev_test_2_running=false
ssh_pid=

compose_dev_test() {
  docker compose \
    --env-file .env \
    --env-file .env.dev_test \
    --profile llama-reranker \
    -f compose.yaml \
    -f compose.dev_test.yaml \
    "$@"
}

compose_dev_test_2() {
  docker compose \
    --env-file .env \
    --env-file .env.dev_test_2 \
    -f compose.yaml \
    -f compose.dev_test_2.yaml \
    "$@"
}

stop_ollama_models() {
  if ! command -v ollama >/dev/null 2>&1; then
    return
  fi
  if ! ollama list >/dev/null 2>&1; then
    if pgrep -f '[o]llama (serve|runner)|[o]llama_llama_server' >/dev/null 2>&1; then
      echo "Ollama is running but its API is unavailable; refusing to assume model memory is free." >&2
      return 1
    fi
    return
  fi
  models=$(ollama ps | awk 'NR > 1 { print $1 }')
  for model in $models; do
    ollama stop "$model" >/dev/null
  done
  remaining=$(ollama ps | awk 'NR > 1 { print $1 }')
  if [ -n "$remaining" ]; then
    echo "Local Ollama models are still loaded; refusing to start dev_test_2." >&2
    return 1
  fi
  if [ -n "$models" ]; then
    echo "Stopped local Ollama models."
  fi
}

stop_dev_test() {
  if [ -f .env.dev_test ]; then
    docker compose \
      --env-file .env \
      --env-file .env.dev_test \
      --profile docling \
      --profile llama-reranker \
      -f compose.yaml \
      -f compose.langfuse.yaml \
      -f compose.dev_test.yaml \
      down
  else
    docker compose -f compose.yaml -f compose.dev_test.yaml down
  fi
  dev_test_running=false
  stop_ollama_models
}

cleanup() {
  if [ -n "$ssh_pid" ]; then
    kill "$ssh_pid" 2>/dev/null || true
    wait "$ssh_pid" 2>/dev/null || true
    ssh_pid=
  fi
  if [ "$dev_test_running" = true ]; then
    stop_dev_test || true
  fi
  if [ "$dev_test_2_running" = true ]; then
    compose_dev_test_2 down || true
  fi
  stop_ollama_models || true
}
trap cleanup EXIT HUP INT TERM

require_files() {
  for file in "$@"; do
    if [ ! -f "$file" ]; then
      echo "Required ignored environment file is missing: $file" >&2
      return 1
    fi
  done
}

run_dev_test() {
  require_files .env .env.dev_test
  if ! command -v ollama >/dev/null 2>&1; then
    echo "Ollama is required for dev_test; install/start the local Ollama runtime first." >&2
    return 1
  fi
  if ! ollama list >/dev/null 2>&1; then
    echo "Ollama is not available; start the local Ollama runtime before dev_test." >&2
    return 1
  fi

  echo "Starting local offline dev_test services."
  dev_test_running=true
  compose_dev_test up -d --build --wait --wait-timeout 1200

  echo "Running synthetic local-model RAG evaluation."
  RAG_EVAL_ENV_FILE=.env.dev_test \
    RAG_APP_URL=https://app.localhost \
    npm --prefix tests/promptfoo run eval:rag:local

  echo "Stopping dev_test containers and unloading Ollama models before continuing."
  stop_dev_test
}

run_dev_test_2() {
  require_files .env .env.dev_test_2
  stop_dev_test

  echo "Starting isolated Infomaniak-backed dev_test_2 services."
  dev_test_2_running=true
  compose_dev_test_2 up -d --build --wait --wait-timeout 1200
  echo "Running the bounded synthetic Infomaniak RAG evaluation."
  RAG_EVAL_ENV_FILE=.env.dev_test_2 \
    RAG_APP_URL=https://app.localhost \
    npm --prefix tests/promptfoo run eval:rag:live
  compose_dev_test_2 down
  dev_test_2_running=false
}

run_preprod_test() {
  require_files .env
  ssh_target=${RAG_PREPROD_SSH_TARGET:-infomaniak}
  ssh_port=${RAG_PREPROD_SSH_PORT:-22}
  if [ -z "${RAG_PREPROD_REMOTE_DIR:-}" ]; then
    echo "Set RAG_PREPROD_REMOTE_DIR to the designated preprod Compose checkout before running." >&2
    return 1
  fi

  if ! ssh -o BatchMode=yes -o ConnectTimeout=10 -p "$ssh_port" "$ssh_target" \
    'docker ps --filter label=com.docker.compose.service=traefik --format "{{.Names}}" | grep -q .' \
    >/dev/null 2>&1; then
    echo "Preprod smoke blocked: no running Compose Traefik service was found on the SSH target." >&2
    echo "Deploy/configure the designated preprod_test VM before running its smoke test." >&2
    return 1
  fi

  echo "Opening a loopback-only SSH tunnel to the preprod HTTPS ingress."
  ssh -N -o BatchMode=yes -o ExitOnForwardFailure=yes \
    -o ServerAliveInterval=30 -o ServerAliveCountMax=3 \
    -p "$ssh_port" -L 127.0.0.1:443:127.0.0.1:443 "$ssh_target" \
    >/dev/null 2>&1 &
  ssh_pid=$!

  ready=false
  attempt=0
  while [ "$attempt" -lt 20 ]; do
    if curl --silent --show-error --insecure --connect-timeout 2 --max-time 4 \
      --resolve app.localhost:443:127.0.0.1 \
      https://app.localhost/actuator/health >/dev/null 2>&1; then
      ready=true
      break
    fi
    attempt=$((attempt + 1))
    sleep 1
  done
  if [ "$ready" != true ]; then
    echo "Preprod HTTPS health check did not become ready through the SSH tunnel." >&2
    return 1
  fi

  echo "Running the bounded authenticated preprod provider smoke."
  RAG_SMOKE_BASE_URL=https://app.localhost \
    RAG_SMOKE_EXPECTED_PROVIDER=infomaniak \
    RAG_SMOKE_CLEANUP=ssh \
    RAG_PREPROD_SSH_TARGET="$ssh_target" \
    RAG_PREPROD_SSH_PORT="$ssh_port" \
    RAG_PREPROD_REMOTE_DIR="$RAG_PREPROD_REMOTE_DIR" \
    sh scripts/testing/provider-smoke.sh
}

case "$environment" in
  dev_test)
    run_dev_test
    ;;
  dev_test_2)
    run_dev_test_2
    ;;
  preprod_test)
    run_preprod_test
    ;;
  all)
    run_dev_test
    run_dev_test_2
    run_preprod_test
    ;;
  *)
    echo "Unknown environment: $environment" >&2
    echo "Usage: $0 dev_test|dev_test_2|preprod_test|all" >&2
    exit 2
    ;;
esac
