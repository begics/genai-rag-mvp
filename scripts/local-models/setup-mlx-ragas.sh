#!/bin/sh
set -eu

if [ "$(uname -s)" != "Darwin" ] || [ "$(uname -m)" != "arm64" ]; then
  echo "The MLX RAGAS evaluator requires macOS on Apple Silicon." >&2
  exit 1
fi
if ! command -v uv >/dev/null 2>&1; then
  echo "Install uv before setting up the MLX RAGAS evaluator." >&2
  exit 1
fi

uv python install 3.12
if [ -x .venv-mlx-ragas/bin/python ]; then
  .venv-mlx-ragas/bin/python -c \
    'import sys; raise SystemExit(0 if sys.version_info[:2] == (3, 12) else 1)' || {
    echo ".venv-mlx-ragas must use Python 3.12; move it aside and rerun setup." >&2
    exit 1
  }
else
  uv venv --python 3.12 .venv-mlx-ragas
fi
uv pip install --python .venv-mlx-ragas/bin/python \
  -r platform-core/models/offline/mlx-ragas/config/requirements.txt

export HF_HOME="$PWD/.mlx-ragas-cache"
export HF_HUB_DISABLE_TELEMETRY=1
.venv-mlx-ragas/bin/python - <<'PY'
from huggingface_hub import snapshot_download

model = "mlx-community/Qwen3-8B-4bit"
print("Downloading the RAGAS evaluator model into the ignored local cache.")
snapshot_download(repo_id=model)
PY

echo "The isolated MLX RAGAS environment and evaluator model are ready."
echo "Run ./scripts/local-models/run-mlx-ragas-eval.sh to evaluate the synthetic dataset."
