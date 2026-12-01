#!/usr/bin/env python3
"""Run local RAGAS metrics against an evaluation dataset."""

import argparse
import json
import math
from pathlib import Path
from urllib.parse import urlparse


DEFAULT_DATASET = Path("platform-core/models/offline/mlx-ragas/config/synthetic-eval.json")
DEFAULT_OUTPUT = Path("tests/results/ragas/evaluation.json")
MODEL = "mlx-community/Qwen3-8B-4bit"
BASE_URL = "http://127.0.0.1:18800/v1"
REQUIRED_FIELDS = {"user_input", "response", "retrieved_contexts", "reference"}


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "Score local RAG responses and retrieved contexts with the "
            "MLX Qwen3-8B RAGAS evaluator."
        )
    )
    parser.add_argument("--dataset", type=Path, default=DEFAULT_DATASET)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    return parser.parse_args()


def load_records(path: Path) -> list[dict[str, object]]:
    try:
        records = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise SystemExit(f"Cannot read evaluation dataset {path}: {error}") from error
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
                f"Dataset row {index + 1} has unsupported fields: "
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


def score_value(scores, index: int, name: str) -> float | None:
    if name not in scores.columns:
        return None
    value = scores.iloc[index][name]
    if value is None:
        return None
    score = float(value)
    return score if math.isfinite(score) else None


def main() -> None:
    args = parse_args()
    records = load_records(args.dataset)
    parsed_url = urlparse(BASE_URL)
    if parsed_url.hostname not in {"127.0.0.1", "localhost", "::1"}:
        raise SystemExit("The evaluator endpoint must remain on loopback.")

    # Imports are delayed so malformed input fails before loading the ML stack.
    from openai import OpenAI
    from ragas import EvaluationDataset, evaluate
    from ragas.llms import llm_factory
    # RAGAS 0.4.4 evaluate() requires these legacy Metric implementations.
    from ragas.metrics import (
        Faithfulness,
        FactualCorrectness,
        LLMContextPrecisionWithReference,
        LLMContextRecall,
    )

    client = OpenAI(
        api_key="local-only",
        base_url=BASE_URL,
        timeout=600.0,
        max_retries=0,
    )
    try:
        evaluator_llm = llm_factory(MODEL, client=client, temperature=0.0)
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
            show_progress=True,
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
        output = {
            "evaluator_model": MODEL,
            "endpoint": BASE_URL,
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

        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(
            json.dumps(output, indent=2, ensure_ascii=False, allow_nan=False) + "\n",
            encoding="utf-8",
        )
        print(f"Evaluated {len(records)} rows with local {MODEL}.")
        print(json.dumps(output["mean_scores"], indent=2, allow_nan=False))
        print(f"Score report: {args.output}")
    finally:
        client.close()


if __name__ == "__main__":
    main()
