#!/usr/bin/env python3
"""Run RAGAS metrics against Infomaniak-hosted evaluator models."""

import argparse
import json
import math
import os
from pathlib import Path
from urllib.parse import urlsplit


DEFAULT_DATASET = Path(
    "platform-core/models/evaluation/ragas/config/synthetic-eval.json"
)
DEFAULT_OUTPUT = Path("tests/results/ragas/evaluation.json")
API_BASE_URL = "https://api.infomaniak.com/2/ai"
REQUIRED_FIELDS = {"user_input", "response", "retrieved_contexts", "reference"}


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Score RAG responses and retrieved contexts with Infomaniak RAGAS."
    )
    parser.add_argument("--dataset", type=Path, default=DEFAULT_DATASET)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    return parser.parse_args()


def required_environment(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise SystemExit(f"Missing required environment variable: {name}")
    return value


def evaluator_configuration() -> tuple[str, str, str, float]:
    api_key = required_environment("INFOMANIAK_AI_API_KEY")
    product_id = required_environment("INFOMANIAK_AI_PRODUCT_ID")
    model = (
        os.environ.get("INFOMANIAK_AI_RAGAS_MODEL", "").strip()
        or os.environ.get("INFOMANIAK_AI_CHAT_MODEL", "").strip()
    )
    if not model:
        raise SystemExit(
            "Missing required evaluator model: INFOMANIAK_AI_RAGAS_MODEL or "
            "INFOMANIAK_AI_CHAT_MODEL"
        )
    try:
        parsed_product_id = int(product_id)
    except ValueError as error:
        raise SystemExit(
            "INFOMANIAK_AI_PRODUCT_ID must be a positive integer"
        ) from error
    if parsed_product_id <= 0:
        raise SystemExit("INFOMANIAK_AI_PRODUCT_ID must be a positive integer")
    try:
        timeout = float(os.environ.get("INFOMANIAK_AI_REQUEST_TIMEOUT_MS", "60000")) / 1000
    except ValueError as error:
        raise SystemExit("INFOMANIAK_AI_REQUEST_TIMEOUT_MS must be positive") from error
    if timeout <= 0:
        raise SystemExit("INFOMANIAK_AI_REQUEST_TIMEOUT_MS must be positive")
    endpoint = f"{API_BASE_URL}/{parsed_product_id}/openai/v1"
    parsed_endpoint = urlsplit(endpoint)
    if parsed_endpoint.scheme != "https" or parsed_endpoint.hostname != "api.infomaniak.com":
        raise SystemExit("Infomaniak evaluator endpoint is invalid")
    return api_key, model, endpoint, timeout


def validate_records(records: object) -> list[dict[str, object]]:
    if not isinstance(records, list) or not records:
        raise SystemExit("The evaluation dataset must be a non-empty JSON array.")
    for index, record in enumerate(records):
        if not isinstance(record, dict):
            raise SystemExit(f"Dataset row {index + 1} must be a JSON object.")
        missing = REQUIRED_FIELDS - record.keys()
        if missing:
            raise SystemExit(
                f"Dataset row {index + 1} is missing: {', '.join(sorted(missing))}."
            )
        unexpected = record.keys() - REQUIRED_FIELDS
        if unexpected:
            raise SystemExit(
                "Dataset row "
                f"{index + 1} has unsupported fields: "
                f"{', '.join(sorted(unexpected))}."
            )
        for field in ("user_input", "response", "reference"):
            if not isinstance(record[field], str) or not record[field].strip():
                raise SystemExit(
                    f"Dataset row {index + 1} requires non-empty text in {field}."
                )
        contexts = record["retrieved_contexts"]
        if (
            not isinstance(contexts, list)
            or not contexts
            or any(
                not isinstance(context, str) or not context.strip()
                for context in contexts
            )
        ):
            raise SystemExit(
                f"Dataset row {index + 1} requires non-empty retrieved_contexts."
            )
    return records


def load_records(path: Path) -> list[dict[str, object]]:
    try:
        records = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise SystemExit(f"Cannot read evaluation dataset {path}: {error}") from error
    return validate_records(records)


def score_value(scores, index: int, name: str) -> float | None:
    if name not in scores.columns:
        return None
    value = scores.iloc[index][name]
    if value is None:
        return None
    score = float(value)
    return score if math.isfinite(score) else None


def evaluate_records(records: list[dict[str, object]]) -> dict[str, object]:
    api_key, model, endpoint, timeout = evaluator_configuration()

    import instructor
    from openai import OpenAI
    from ragas import EvaluationDataset, evaluate
    from ragas.llms import llm_factory
    from ragas.metrics import (
        Faithfulness,
        FactualCorrectness,
        LLMContextPrecisionWithReference,
        LLMContextRecall,
    )

    client = OpenAI(
        api_key=api_key,
        base_url=endpoint,
        timeout=timeout,
        max_retries=0,
    )
    try:
        evaluator_llm = llm_factory(
            model,
            client=client,
            mode=instructor.Mode.JSON_SCHEMA,
            temperature=0.0,
        )
        result = evaluate(
            dataset=EvaluationDataset.from_list(records),
            metrics=[
                Faithfulness(llm=evaluator_llm),
                LLMContextRecall(llm=evaluator_llm),
                LLMContextPrecisionWithReference(
                    llm=evaluator_llm, name="context_precision"
                ),
                FactualCorrectness(llm=evaluator_llm),
            ],
            raise_exceptions=True,
            show_progress=False,
        )
        scores = result.to_pandas()
        metric_names = [
            "faithfulness",
            "context_recall",
            "context_precision",
            "factual_correctness",
        ]
        score_columns = {
            "faithfulness": "faithfulness",
            "context_recall": "context_recall",
            "context_precision": "context_precision",
            "factual_correctness": "factual_correctness(mode=f1)",
        }
        missing_scores = set(score_columns.values()) - set(scores.columns)
        if missing_scores:
            raise RuntimeError(
                "RAGAS did not return expected metric scores: "
                f"{', '.join(sorted(missing_scores))}."
            )
        return {
            "evaluator_provider": "Infomaniak AI",
            "evaluator_model": model,
            "endpoint": endpoint,
            "metrics": metric_names,
            "results": [
                {
                    "case": index + 1,
                    **{
                        name: score_value(scores, index, score_columns[name])
                        for name in metric_names
                    },
                }
                for index in range(len(records))
            ],
            "mean_scores": {
                name: (
                    None
                    if scores[score_columns[name]].dropna().empty
                    else float(scores[score_columns[name]].mean())
                )
                for name in metric_names
            },
        }
    finally:
        client.close()


def main() -> None:
    args = parse_args()
    records = load_records(args.dataset)
    output = evaluate_records(records)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(
        json.dumps(output, indent=2, ensure_ascii=False, allow_nan=False) + "\n",
        encoding="utf-8",
    )
    print(
        f"Evaluated {len(records)} rows with Infomaniak "
        f"{output['evaluator_model']}."
    )
    print(json.dumps(output["mean_scores"], indent=2, allow_nan=False))
    print(f"Score report: {args.output}")


if __name__ == "__main__":
    main()
