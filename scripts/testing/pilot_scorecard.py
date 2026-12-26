"""Compare reviewed baseline and assisted tasks from a local CSV."""
import argparse
import csv
import json
import math
from decimal import Decimal, InvalidOperation
from pathlib import Path

ARMS = ("baseline", "assisted")
OUTCOMES = ("accepted", "rejected", "failed")
VERIFIERS = ("pass", "fail", "none")
FIELDS = ["use_case", "task_id", "reviewer"] + [
    f"{arm}_{field}" for arm in ARMS
    for field in ("seconds", "outcome", "verifier", "cost_chf")
]


def number(value, key):
    try:
        result = Decimal(value)
    except InvalidOperation:
        raise ValueError(f"invalid {key}") from None
    if not result.is_finite() or result < 0 or result > 10**12 or result.as_tuple().exponent < -9:
        raise ValueError(f"invalid {key}")
    return result


def read_pairs(stream):
    reader = csv.DictReader(stream, strict=True)
    if sorted(reader.fieldnames or []) != sorted(FIELDS):
        raise ValueError("expected the columns in pilot_example.csv exactly once")
    groups = {}
    seen = set()
    for raw in reader:
        try:
            if None in raw or None in raw.values():
                raise ValueError("wrong column count")
            row = {key: value.strip() for key, value in raw.items()}
            for key in ("use_case", "task_id", "reviewer"):
                if not row[key]:
                    raise ValueError(f"missing {key}")
            case = row["use_case"]
            if case not in ("engineering", "document"):
                raise ValueError("invalid use_case")
            identity = case, row["task_id"]
            if identity in seen:
                raise ValueError("duplicate task_id in use_case")
            seen.add(identity)
            pair = {}
            for arm in ARMS:
                for field, choices in (("outcome", OUTCOMES), ("verifier", VERIFIERS)):
                    key = f"{arm}_{field}"
                    if row[key] not in choices:
                        raise ValueError(f"invalid {key}")
                seconds = f"{arm}_seconds"
                cost = f"{arm}_cost_chf"
                pair[arm] = dict(seconds=number(row[seconds], seconds),
                                 outcome=row[f"{arm}_outcome"],
                                 verifier=row[f"{arm}_verifier"],
                                 cost=number(row[cost], cost) if row[cost] else None)
            groups.setdefault(case, []).append(pair)
        except ValueError as exc:
            raise ValueError(f"line {reader.line_num}: {exc}") from exc
    if not groups:
        raise ValueError("no task pairs")
    return groups


def summarize(runs):
    times = sorted(run["seconds"] for run in runs)
    outcomes = [run["outcome"] for run in runs]
    checks = [run["verifier"] for run in runs]
    priced = [run["cost"] for run in runs if run["cost"] is not None]
    known = sum(priced)
    accepted = outcomes.count("accepted")
    complete = len(priced) == len(runs)
    return {
        "outcomes": {key: outcomes.count(key) for key in OUTCOMES},
        "acceptance_rate": accepted / len(runs),
        "verifier": {key: checks.count(key) for key in VERIFIERS},
        "p95_seconds": float(times[math.ceil(.95 * len(times)) - 1]),
        "unpriced_runs": len(runs) - len(priced),
        "known_cost_chf": float(known),
        "total_cost_chf": float(known) if complete else None,
        "cost_per_accepted_chf": float(known / accepted) if complete and accepted else None,
    }


def score(pairs):
    matched = [p for p in pairs if all(p[a]["outcome"] == "accepted" for a in ARMS)]
    saved = sum(p["baseline"]["seconds"] - p["assisted"]["seconds"] for p in matched)
    return {
        "pairs": len(pairs),
        "both_accepted": len(matched),
        "seconds_saved": float(saved) if matched else None,
        "mean_seconds_saved": float(saved / len(matched)) if matched else None,
        **{arm: summarize([p[arm] for p in pairs]) for arm in ARMS},
    }


def scorecard(stream):
    return {case: score(pairs) for case, pairs in read_pairs(stream).items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    args = parser.parse_args()
    try:
        with args.csv.open(encoding="utf-8-sig", newline="") as stream:
            report = scorecard(stream)
    except (OSError, ValueError, csv.Error) as exc:
        parser.error(str(exc))
    print(json.dumps(report, indent=2, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
