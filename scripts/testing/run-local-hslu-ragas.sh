#!/bin/sh
set -eu

node tests/promptfoo/run-live-eval.mjs --hslu --local --ragas-dataset
./scripts/local-models/run-mlx-ragas-eval.sh \
  --dataset tests/results/ragas/hslu-live-dataset.json \
  --output tests/results/ragas/hslu-ragas-evaluation.json
