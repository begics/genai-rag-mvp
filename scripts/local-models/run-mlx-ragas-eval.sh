#!/bin/sh
set -eu

VENV=".venv-mlx-ragas"
MODEL="mlx-community/Qwen3-8B-4bit"
HOST="127.0.0.1"
PORT="18800"
HF_HOME="$PWD/.mlx-ragas-cache"
SERVER_LOG="$HF_HOME/server.log"

if [ ! -x "$VENV/bin/python" ] || [ ! -x "$VENV/bin/mlx_lm.server" ]; then
  echo "Run ./scripts/local-models/setup-mlx-ragas.sh first." >&2
  exit 1
fi
if [ ! -d "$HF_HOME" ]; then
  echo "The MLX model cache is missing; run ./scripts/local-models/setup-mlx-ragas.sh first." >&2
  exit 1
fi
if lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  echo "Port $PORT is already in use; stop its listener before evaluating." >&2
  exit 1
fi

mkdir -p "$HF_HOME" tests/results/ragas
export HF_HOME
export HF_HUB_OFFLINE=1
export HF_HUB_DISABLE_TELEMETRY=1
export RAGAS_DO_NOT_TRACK=true
export RAGAS_ANALYTICS_ENABLED=false
export RAGAS_TELEMETRY_ENABLED=false
export DO_NOT_TRACK=1
export DISABLE_TELEMETRY=1
export LANGCHAIN_TRACING_V2=false

"$VENV/bin/mlx_lm.server" \
  --model "$MODEL" \
  --host "$HOST" \
  --port "$PORT" \
  --chat-template-args '{"enable_thinking": false}' \
  >"$SERVER_LOG" 2>&1 &
SERVER_PID=$!
cleanup() {
  kill "$SERVER_PID" 2>/dev/null || true
  wait "$SERVER_PID" 2>/dev/null || true
}
trap cleanup EXIT HUP INT TERM

ready=0
attempt=0
while [ "$attempt" -lt 180 ]; do
  if curl --silent --fail "http://$HOST:$PORT/v1/models" >/dev/null; then
    ready=1
    break
  fi
  if ! kill -0 "$SERVER_PID" 2>/dev/null; then
    echo "MLX-LM server stopped during startup; inspect $SERVER_LOG." >&2
    exit 1
  fi
  attempt=$((attempt + 1))
  sleep 1
done
if [ "$ready" -ne 1 ]; then
  echo "MLX-LM server did not become ready; inspect $SERVER_LOG." >&2
  exit 1
fi

"$VENV/bin/python" scripts/local-models/mlx_ragas_eval.py "$@"
