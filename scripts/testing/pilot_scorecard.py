"""Compare reviewed baseline and assisted tasks from a local CSV."""
import argparse
import csv
import json
import math
from collections import Counter
from decimal import Decimal, InvalidOperation
from pathlib import Path
from statistics import NormalDist

ARMS = ("baseline", "assisted")
OUTCOMES = ("accepted", "rejected", "failed")
VERIFIERS = ("pass", "fail", "none")
ERROR_FLAGS = ("yes", "no", "unknown")
FIELDS = ["use_case", "task_id", "reviewer"] + [
    f"{arm}_{field}" for arm in ARMS
    for field in ("seconds", "outcome", "verifier", "cost_chf")
]
OPTIONAL = {f"{arm}_{field}" for arm in ARMS
            for field in ("serious_error", "review_seconds", "revision", "trace_id")}


def number(value, key):
    try:
        result = Decimal(value)
    except InvalidOperation:
        raise ValueError(f"invalid {key}") from None
    if not result.is_finite() or result < 0 or result > 10**12 or result.as_tuple().exponent < -9:
        raise ValueError(f"invalid {key}")
    return result


def read_run(row, arm):
    def field(name):
        return row.get(f"{arm}_{name}", "")

    def choice(name, choices, default=""):
        value = field(name) or default
        if value not in choices:
            raise ValueError(f"invalid {arm}_{name}")
        return value

    def optional_number(name):
        return number(field(name), f"{arm}_{name}") if field(name) else None

    return {
        "seconds": number(field("seconds"), f"{arm}_seconds"),
        "outcome": choice("outcome", OUTCOMES),
        "verifier": choice("verifier", VERIFIERS),
        "cost": optional_number("cost_chf"),
        "serious_error": choice("serious_error", ERROR_FLAGS, "unknown"),
        "review_seconds": optional_number("review_seconds"),
        "revision": field("revision") or None,
        "trace_id": field("trace_id") or None,
    }


def read_pairs(stream):
    reader = csv.DictReader(stream, strict=True)
    headers = reader.fieldnames or []
    columns = set(headers)
    required = set(FIELDS)
    if len(columns) != len(headers) or required - columns or columns - required - OPTIONAL:
        raise ValueError("missing, duplicate or unexpected columns (see pilot_example.csv)")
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
            pair = {arm: read_run(row, arm) for arm in ARMS}
            pair["task_id"] = row["task_id"]
            groups.setdefault(case, []).append(pair)
        except ValueError as exc:
            raise ValueError(f"line {reader.line_num}: {exc}") from exc
    if not groups:
        raise ValueError("no task pairs")
    return groups


def wilson(count, n, confidence=.95):
    """Two-sided Wilson score interval for a proportion."""
    if not n:
        return None
    z = NormalDist().inv_cdf((1 + confidence) / 2)
    z2 = z * z
    center = count + z2 / 2
    margin = z * math.sqrt(count * (n - count) / n + z2 / 4)
    return [0 if count == 0 else (center - margin) / (n + z2),
            1 if count == n else (center + margin) / (n + z2)]


def summarize(runs):
    n = len(runs)
    times = sorted(run["seconds"] for run in runs)
    outcomes = [run["outcome"] for run in runs]
    checks = [run["verifier"] for run in runs]
    priced = [run["cost"] for run in runs if run["cost"] is not None]
    reviews = [run["review_seconds"] for run in runs if run["review_seconds"] is not None]
    review_time = float(sum(reviews)) if reviews else None
    total_review = review_time if len(reviews) == n else None
    errors = Counter(run["serious_error"] for run in runs)
    assessed = n - errors["unknown"]
    accepted_flags = Counter(run["serious_error"] for run in runs if run["outcome"] == "accepted")
    known = sum(priced)
    accepted = outcomes.count("accepted")
    complete = len(priced) == n
    return {
        "outcomes": {key: outcomes.count(key) for key in OUTCOMES},
        "acceptance_rate": accepted / n,
        "acceptance_rate_ci95": wilson(accepted, n),
        "serious_errors": {key: errors[key] for key in ERROR_FLAGS},
        "serious_error_rate": errors["yes"] / assessed if assessed else None,
        "serious_error_rate_ci95": wilson(errors["yes"], assessed),
        "accepted_without_serious_error": accepted_flags["no"],
        "accepted_with_serious_error": accepted_flags["yes"],
        "accepted_unknown_serious_error": accepted_flags["unknown"],
        "confirmed_success_rate": accepted_flags["no"] / n,
        "confirmed_success_rate_ci95": wilson(accepted_flags["no"], n),
        "verifier": {key: checks.count(key) for key in VERIFIERS},
        "p95_seconds": float(times[math.ceil(.95 * len(times)) - 1]),
        "linked_runs": sum(bool(r["revision"] and r["trace_id"]) for r in runs),
        "review_coverage": len(reviews) / n,
        "unknown_review_runs": n - len(reviews),
        "known_review_seconds": review_time,
        "total_review_seconds": total_review,
        "total_review_minutes": total_review / 60 if total_review is not None else None,
        "cost_coverage": len(priced) / n,
        "unpriced_runs": n - len(priced),
        "known_cost_chf": float(known),
        "total_cost_chf": float(known) if complete else None,
        "cost_per_accepted_chf": float(known / accepted) if complete and accepted else None,
    }


def score(pairs, include_links=False):
    n = len(pairs)
    counts = Counter((p["baseline"]["outcome"], p["assisted"]["outcome"]) for p in pairs)
    gained = sum(counts[b, "accepted"] for b in OUTCOMES if b != "accepted")
    lost = sum(counts["accepted", a] for a in OUTCOMES if a != "accepted")
    # Bonferroni intervals on discordant pair proportions preserve the pairing.
    gain_low, gain_high = wilson(gained, n, .975)
    loss_low, loss_high = wilson(lost, n, .975)
    matched = [p for p in pairs if all(p[a]["outcome"] == "accepted" for a in ARMS)]
    saved = sum(p["baseline"]["seconds"] - p["assisted"]["seconds"] for p in matched)
    result = {
        "pairs": n,
        "paired_outcomes": {b: {a: counts[b, a] for a in OUTCOMES} for b in OUTCOMES},
        "both_accepted": len(matched),
        "baseline_only_accepted": lost,
        "assisted_only_accepted": gained,
        "neither_accepted": n - len(matched) - lost - gained,
        "acceptance_rate_delta": (gained - lost) / n,
        "acceptance_rate_delta_ci95": [gain_low - loss_high, gain_high - loss_low],
        "seconds_saved": float(saved) if matched else None,
        "mean_seconds_saved": float(saved / len(matched)) if matched else None,
        **{arm: summarize([p[arm] for p in pairs]) for arm in ARMS},
    }
    if include_links:
        result["links"] = {
            p["task_id"]: {arm: {k: p[arm][k] for k in ("revision", "trace_id")} for arm in ARMS}
            for p in pairs
        }
    return result


def scorecard(stream, *, include_links=False):
    return {case: score(pairs, include_links) for case, pairs in read_pairs(stream).items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    parser.add_argument("--include-links", action="store_true",
                        help="include task IDs and per-attempt revision and trace IDs")
    args = parser.parse_args()
    try:
        with args.csv.open(encoding="utf-8-sig", newline="") as stream:
            report = scorecard(stream, include_links=args.include_links)
    except (OSError, ValueError, csv.Error) as exc:
        parser.error(str(exc))
    print(json.dumps(report, indent=2, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
