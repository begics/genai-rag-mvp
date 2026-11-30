#!/bin/sh
set -eu

if [ "$(uname -s)" != "Darwin" ] || [ "$(uname -m)" != "arm64" ]; then
  echo "MLX Whisper requires macOS on Apple Silicon." >&2
  exit 1
fi
if ! command -v brew >/dev/null 2>&1 || ! command -v uv >/dev/null 2>&1; then
  echo "Install Homebrew and uv before setting up MLX Whisper." >&2
  exit 1
fi

if ! command -v ffmpeg >/dev/null 2>&1; then
  brew install ffmpeg
fi

uv python install 3.12
uv venv --python 3.12 .venv-mlx-whisper
uv pip install --python .venv-mlx-whisper/bin/python \
  -r platform-core/models/offline/mlx-whisper/config/requirements.txt

python3 - <<'PY'
import os
import secrets
from pathlib import Path

env_file = Path(".env")
if not env_file.is_file():
    raise SystemExit("Copy .env.example to .env before setting up MLX Whisper.")
lines = env_file.read_text().splitlines()
key = "RAG_MLX_WHISPER_API_TOKEN"
found = False
for index, line in enumerate(lines):
    if line.startswith(f"{key}="):
        if not line.partition("=")[2].strip():
            lines[index] = f"{key}={secrets.token_hex(32)}"
        found = True
        break
if not found:
    lines.append(f"{key}={secrets.token_hex(32)}")
env_file.write_text("\n".join(lines) + "\n")
env_file.chmod(0o600)
PY

HF_HOME="$PWD/.mlx-whisper-cache" .venv-mlx-whisper/bin/python - <<'PY'
from pathlib import Path
from huggingface_hub import snapshot_download

model = "mlx-community/whisper-large-v3-turbo"
for line in Path(".env").read_text().splitlines():
    if line.startswith("RAG_MLX_WHISPER_MODEL="):
        configured = line.partition("=")[2].strip()
        if configured:
            model = configured
        break
print("Downloading configured MLX Whisper checkpoint to the ignored local cache.")
snapshot_download(repo_id=model)
PY

echo "MLX Whisper dependencies and local API token are ready."
echo "Start the host service with: ./scripts/local-models/run-mlx-whisper.sh"
