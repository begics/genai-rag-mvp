#!/bin/sh
set -eu

# Paid Infomaniak-backed evaluations plus Infomaniak RAGAS scoring.
# Run on demand with `sh scripts/testing/full-gate.sh`.

root=$(git rev-parse --show-toplevel)
cd "$root"

echo "Running the Infomaniak live gate (paid calls)."
sh scripts/testing/live-gate.sh

echo "Running the HSLU RAGAS evaluation with Infomaniak as answer and judge model."
RAG_CONFIRM_PAID_EVALUATION=YES sh scripts/testing/run-infomaniak-hslu-ragas.sh

echo "All Infomaniak-backed full-gate checks passed."
