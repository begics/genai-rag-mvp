#!/bin/sh
set -eu

if [ ! -x .venv-mlx-whisper/bin/python ]; then
  echo "Run ./scripts/local-models/setup-mlx-whisper.sh first." >&2
  exit 1
fi
if [ ! -f .env ]; then
  echo "Copy .env.example to .env first." >&2
  exit 1
fi

read_env_value() {
  awk -F= -v key="$1" '$1 == key {sub(/^[^=]*=/, ""); print; exit}' .env
}

export RAG_MLX_WHISPER_API_TOKEN="$(read_env_value RAG_MLX_WHISPER_API_TOKEN)"
export RAG_MLX_WHISPER_MODEL="$(read_env_value RAG_MLX_WHISPER_MODEL)"
export RAG_MLX_WHISPER_LANGUAGE="$(read_env_value RAG_MLX_WHISPER_LANGUAGE)"
export HF_HOME="$PWD/.mlx-whisper-cache"
mkdir -p "$HF_HOME"
exec .venv-mlx-whisper/bin/python scripts/local-models/mlx_whisper_server.py
