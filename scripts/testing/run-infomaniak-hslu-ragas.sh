#!/bin/sh
set -eu

echo "Collecting Infomaniak-backed HSLU answers and scoring them with Infomaniak RAGAS."
RAG_CONFIRM_PAID_EVALUATION=YES sh scripts/testing/test.sh eval ragas-live
RAG_CONFIRM_PAID_EVALUATION=YES \
  ./scripts/local-models/run-infomaniak-ragas-eval.sh \
  --dataset tests/results/ragas/hslu-live-dataset.json \
  --output tests/results/ragas/hslu-ragas-evaluation.json \
  --dataset-name hslu-and-error-cases
