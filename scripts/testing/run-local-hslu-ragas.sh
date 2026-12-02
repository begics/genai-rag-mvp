#!/bin/sh
set -eu

sh scripts/testing/test.sh eval ragas-local
./scripts/local-models/run-mlx-ragas-eval.sh \
  --dataset tests/results/ragas/hslu-live-dataset.json \
  --output tests/results/ragas/hslu-ragas-evaluation.json
