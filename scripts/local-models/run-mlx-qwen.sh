#!/bin/sh
set -eu

MODEL="${MLX_LM_MODEL:-mlx-community/Qwen2.5-Coder-14B-Instruct-4bit}"
HOST="${MLX_LM_HOST:-127.0.0.1}"
PORT="${MLX_LM_PORT:-8080}"
VENV="${MLX_LM_VENV:-$HOME/.mlx}"
PYTHON="$VENV/bin/python"

if [ "$(uname -s)" != "Darwin" ] || [ "$(uname -m)" != "arm64" ]; then
  echo "MLX Qwen requires macOS on Apple Silicon." >&2
  exit 1
fi

if [ ! -x "$PYTHON" ]; then
  echo "MLX virtual environment not found at $VENV." >&2
  echo "Create it and install mlx-lm, or set MLX_LM_VENV to its path." >&2
  exit 1
fi

echo "Starting $MODEL at http://$HOST:$PORT/v1"
exec "$PYTHON" -m mlx_lm.server \
  --model "$MODEL" \
  --host "$HOST" \
  --port "$PORT"
