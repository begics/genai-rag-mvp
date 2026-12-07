#!/bin/sh
set -eu

echo "Collecting Infomaniak-backed HSLU answers (paid calls) for local MLX RAGAS scoring."
sh scripts/testing/test.sh eval ragas-live
./scripts/local-models/run-mlx-ragas-eval.sh \
  --dataset tests/results/ragas/hslu-live-dataset.json \
  --output tests/results/ragas/hslu-ragas-evaluation.json
