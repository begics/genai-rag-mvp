#!/bin/sh
set -eu

dataset="platform-core/models/evaluation/ragas/config/synthetic-eval.json"
output="tests/results/ragas/evaluation.json"
dataset_name="synthetic-ragas"
if [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
  echo "Refusing paid Infomaniak RAGAS evaluation without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
  exit 1
fi

env_file=${RAG_EVAL_ENV_FILE:-.env.dev_test_2}
case "$env_file" in
  .env.dev_test_2|.env.integration_test) ;;
  *)
    echo "RAG_EVAL_ENV_FILE must name .env.dev_test_2 or .env.integration_test." >&2
    exit 1
    ;;
esac

while [ "$#" -gt 0 ]; do
  case "$1" in
    --dataset) dataset=$2; shift 2 ;;
    --output) output=$2; shift 2 ;;
    --dataset-name) dataset_name=$2; shift 2 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

[ -f "$dataset" ] || { echo "RAGAS dataset is missing: $dataset" >&2; exit 1; }
mkdir -p "$(dirname "$output")"
temporary="${output}.tmp"
trap 'rm -f "$temporary"' EXIT HUP INT TERM
docker compose --profile ragas --env-file .env --env-file "$env_file" \
  -f compose.yaml exec -T ragas-service \
  python /app/submit_ragas_job.py --dataset-name "$dataset_name" \
  <"$dataset" >"$temporary"
mv "$temporary" "$output"
echo "Score report: $output"
