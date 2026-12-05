"""Opt-in supplied-evidence SLM benchmark; not an application retrieval test."""
import argparse
import hashlib
import json
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from uuid import uuid4

MODELS = ["gemma4:e2b-it-qat", "gemma4:e4b-it-qat"]
UNKNOWN = "I don't know based on the indexed sources."


def request(path, payload=None):
    body = None if payload is None else json.dumps(payload).encode()
    req = urllib.request.Request("http://127.0.0.1:11435" + path, data=body,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as response:
        return json.load(response)


def run(corpus_path, output):
    if output.exists():
        raise ValueError("Refusing to overwrite a benchmark report")
    raw = corpus_path.read_bytes()
    full = json.loads(raw)["corpus"]
    document = full["documents"][0]
    cases = [case for case in full["cases"] if case["evidence"] == [document["id"]]]
    if len(cases) != 4 or sum(case["negative"] for case in cases) != 2:
        raise ValueError("Unexpected HSLU smoke subset")
    report = {"startedAt": datetime.now(timezone.utc).isoformat(), "complete": False,
              "passed": False, "scope": "supplied-evidence-only-no-retrieval-or-grounding-checker",
              "datasetSha256": hashlib.sha256(raw).hexdigest(), "expectedRequests": 16,
              "providerApiCostChf": 0, "hostCost": "UNMEASURED",
              "records": [], "models": []}
    try:
        catalog = {model["name"]: model for model in request("/api/tags")["models"]}
        for name in MODELS:
            if name not in catalog:
                raise ValueError("Required model not downloaded: " + name)
            report["models"].append(catalog[name])
            for pass_number in (1, 2):
                project = "EVAL-" + str(uuid4())
                evidence = document["content"].replace("{project}", project)
                for case in cases:
                    question = case["question"].replace("{project}", project)
                    started = time.monotonic()
                    result = request("/api/chat", {
                        "model": name, "stream": False, "think": False, "keep_alive": 0,
                        "options": {"temperature": 0, "num_ctx": 8192, "num_predict": 128},
                        "messages": [
                            {"role": "system", "content": "Use only supplied evidence. If the requested fact "
                             "is missing, reply exactly: " + UNKNOWN + " Otherwise return only requested "
                             "values, separated by '; ' in the order asked. Do not add explanations or claims."},
                            {"role": "user", "content": "Evidence:\n" + evidence + "\nQuestion:\n" + question}]})
                    if result.get("model") != name or result.get("done") is not True:
                        raise ValueError("Unexpected model identity or incomplete generation")
                    answer = result["message"]["content"].strip()
                    correct = answer in [
                        UNKNOWN, "I could not find an answer in the indexed sources.",
                        "I could not verify that the retrieved evidence supports a reliable answer."
                    ] if case["negative"] else answer.casefold() == "; ".join(case["required"]).casefold()
                    report["records"].append({
                        "model": name, "pass": pass_number, "case": case["id"],
                        "negative": case["negative"], "required": case["required"],
                        "answer": answer, "correct": correct,
                        "elapsedMillis": round((time.monotonic() - started) * 1000),
                        "inputTokens": result.get("prompt_eval_count"),
                        "outputTokens": result.get("eval_count"),
                        "doneReason": result.get("done_reason")})
        report["complete"] = len(report["records"]) == 16
        report["passed"] = report["complete"] and all(row["correct"] for row in report["records"])
    except Exception as error:
        report["failureType"] = type(error).__name__
        raise
    finally:
        report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print("Private SLM report:", output)
    for model in MODELS:
        rows = [row for row in report["records"] if row["model"] == model]
        print(model, "strict passes:", sum(row["correct"] for row in rows), "/", len(rows))
    if not report["passed"]:
        raise SystemExit("Strict SLM quality gate failed; inspect private report")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--corpus", type=Path, required=True)
    cli.add_argument("--output", type=Path, required=True)
    cli.add_argument("--target", choices=["preprod_test"], required=True)
    args = cli.parse_args()
    run(args.corpus, args.output)
