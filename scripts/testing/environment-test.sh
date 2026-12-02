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
preprod_redirect_uri=
preprod_keycloak_client_id=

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
  status=$?
  cleanup_failed=false
  if [ -n "$preprod_redirect_uri" ] && ! remove_preprod_redirect_uri; then
    echo "Failed to remove the temporary preprod Keycloak redirect URI." >&2
    cleanup_failed=true
  fi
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
  if [ "$cleanup_failed" = true ]; then
    exit 1
  fi
  exit "$status"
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

preprod_keycloak_exec() {
  remote_script=$1
  ssh -o BatchMode=yes -o ConnectTimeout=10 -p "$ssh_port" "$ssh_target" \
    "cd '$RAG_PREPROD_REMOTE_DIR' && docker compose --env-file .env --env-file .env.preprod_test -f compose.yaml -f compose.preprod_test.yaml exec -T keycloak sh -ec '$remote_script'"
}

preprod_keycloak_client_config() {
  preprod_keycloak_exec \
    '/opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1; /opt/keycloak/bin/kcadm.sh get clients -r rag -q clientId=rag-assistant --fields id,redirectUris'
}

remove_preprod_redirect_uri() {
  client_config=$(preprod_keycloak_client_config) || return 1
  redirect_index=$(printf '%s' "$client_config" | node -e '
    let input = "";
    process.stdin.on("data", (chunk) => input += chunk);
    process.stdin.on("end", () => {
      const clients = JSON.parse(input);
      if (clients.length !== 1) process.exit(1);
      console.log(clients[0].redirectUris.indexOf(process.argv[1]));
    });
  ' "$preprod_redirect_uri") || return 1
  if [ "$redirect_index" -ge 0 ]; then
    preprod_keycloak_exec \
      "/opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user \"\$KC_BOOTSTRAP_ADMIN_USERNAME\" --password \"\$KC_BOOTSTRAP_ADMIN_PASSWORD\" >/dev/null 2>&1; /opt/keycloak/bin/kcadm.sh update clients/$preprod_keycloak_client_id -r rag -d redirectUris[$redirect_index] >/dev/null"
  fi
  preprod_redirect_uri=
  preprod_keycloak_client_id=
}

allow_preprod_redirect_uri() {
  client_config=$(preprod_keycloak_client_config) || return 1
  preprod_keycloak_client_id=$(printf '%s' "$client_config" | node -e '
    let input = "";
    process.stdin.on("data", (chunk) => input += chunk);
    process.stdin.on("end", () => {
      const clients = JSON.parse(input);
      if (clients.length !== 1) process.exit(1);
      console.log(clients[0].id);
    });
  ') || return 1
  case "$preprod_keycloak_client_id" in
    ????????-????-????-????-????????????) ;;
    *) echo "Could not identify the preprod Keycloak client." >&2; return 1 ;;
  esac
  redirect_index=$(printf '%s' "$client_config" | node -e '
    let input = "";
    process.stdin.on("data", (chunk) => input += chunk);
    process.stdin.on("end", () => {
      const clients = JSON.parse(input);
      if (clients.length !== 1) process.exit(1);
      console.log(clients[0].redirectUris.indexOf(process.argv[1]));
    });
  ' "$preprod_redirect_uri") || return 1
  if [ "$redirect_index" -lt 0 ]; then
    preprod_keycloak_exec \
      "/opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user \"\$KC_BOOTSTRAP_ADMIN_USERNAME\" --password \"\$KC_BOOTSTRAP_ADMIN_PASSWORD\" >/dev/null 2>&1; /opt/keycloak/bin/kcadm.sh update clients/$preprod_keycloak_client_id -r rag -s redirectUris+=$preprod_redirect_uri >/dev/null" ||
      return 1
  else
    preprod_redirect_uri=
    preprod_keycloak_client_id=
  fi
}

run_preprod_test() {
  require_files .env
  ssh_target=${RAG_PREPROD_SSH_TARGET:-infomaniak}
  ssh_port=${RAG_PREPROD_SSH_PORT:-22}
  local_https_port=${RAG_PREPROD_LOCAL_HTTPS_PORT:-8443}
  if [ -z "${RAG_PREPROD_REMOTE_DIR:-}" ]; then
    echo "Set RAG_PREPROD_REMOTE_DIR to the designated preprod Compose checkout before running." >&2
    return 1
  fi
  if ! printf '%s\n' "$local_https_port" | grep -Eq '^[0-9]{4,5}$' ||
    ! awk -v port="$local_https_port" 'BEGIN { exit !(port >= 1024 && port <= 65535) }'; then
    echo "RAG_PREPROD_LOCAL_HTTPS_PORT must be an unprivileged TCP port from 1024 to 65535." >&2
    return 1
  fi
  case "$ssh_target" in
    *[!A-Za-z0-9_.@-]*|'') echo "RAG_PREPROD_SSH_TARGET contains unsupported characters." >&2; return 1 ;;
  esac
  case "$RAG_PREPROD_REMOTE_DIR" in
    /*) ;;
    *) echo "RAG_PREPROD_REMOTE_DIR must be an absolute path." >&2; return 1 ;;
  esac
  case "$RAG_PREPROD_REMOTE_DIR" in
    *[!A-Za-z0-9_./-]*) echo "RAG_PREPROD_REMOTE_DIR contains unsupported characters." >&2; return 1 ;;
  esac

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
    -p "$ssh_port" -L "127.0.0.1:$local_https_port:127.0.0.1:443" "$ssh_target" \
    >/dev/null 2>&1 &
  ssh_pid=$!

  ready=false
  attempt=0
  while [ "$attempt" -lt 20 ]; do
    if curl --silent --show-error --insecure --connect-timeout 2 --max-time 4 \
      --fail \
      --resolve "app.localhost:$local_https_port:127.0.0.1" \
      "https://app.localhost:$local_https_port/" >/dev/null 2>&1; then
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

  preprod_redirect_uri="https://app.localhost:$local_https_port/login/oauth2/code/keycloak"
  echo "Temporarily allowing the exact loopback tunnel callback in preprod Keycloak."
  allow_preprod_redirect_uri

  echo "Running the bounded authenticated preprod provider smoke."
  RAG_SMOKE_BASE_URL="https://app.localhost:$local_https_port" \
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
