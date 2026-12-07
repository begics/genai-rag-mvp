#!/bin/sh
set -eu

# Paid Infomaniak-backed evaluations plus local MLX RAGAS scoring.
# Run on demand with `sh scripts/testing/full-gate.sh`.

root=$(git rev-parse --show-toplevel)
cd "$root"

echo "Running the Infomaniak live gate (paid calls)."
sh scripts/testing/live-gate.sh

if [ ! -x .venv-mlx-ragas/bin/mlx_lm.server ] || [ ! -d .mlx-ragas-cache ]; then
  echo "Set up the local MLX RAGAS evaluator with ./scripts/local-models/setup-mlx-ragas.sh first." >&2
  exit 1
fi

echo "Running the HSLU RAGAS evaluation against Infomaniak answers."
sh scripts/testing/run-local-hslu-ragas.sh

echo "All Infomaniak-backed full-gate checks passed."
