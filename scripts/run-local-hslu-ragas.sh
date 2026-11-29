#!/bin/sh
set -eu

node promptfoo/run-live-eval.mjs --hslu --local --ragas-dataset
./scripts/run-mlx-ragas-eval.sh \
  --dataset .ragas-results/hslu-live-dataset.json \
  --output .ragas-results/hslu-ragas-evaluation.json
