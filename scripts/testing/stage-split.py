#!/usr/bin/env python3
"""Reads the rag.query.stage.duration timers of a running rag-service and prints the stage split.

The script only reads. It sends no queries and uses no provider, so it costs nothing itself; the cost is
in the queries you run between the two snapshots. Credentials come from the environment, never from
arguments or files:

  RAG_METRICS_BEARER   a bearer token for the rag-service (sent as Authorization: Bearer ...)
  RAG_METRICS_COOKIE   or a session cookie header value (sent as Cookie: ...)

Typical use (see docs/rag-cost-profile.md):

  python3 scripts/testing/stage-split.py snapshot --base-url http://127.0.0.1:8080 --out before.json
  ... run the real queries ...
  python3 scripts/testing/stage-split.py report   --base-url http://127.0.0.1:8080 --since before.json
"""
import argparse
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

METRIC = "rag.query.stage.duration"
STAGES = ["plan", "search", "rerank", "statistics", "prompt", "answer_cache", "answer", "grounding"]


def read_timer(base_url, stage, opener=urllib.request.urlopen):
    """Returns (count, total_seconds, max_seconds) for one stage; zeros if it has no data yet."""
    query = urllib.parse.urlencode({"tag": f"stage:{stage}"})
    request = urllib.request.Request(f"{base_url.rstrip('/')}/actuator/metrics/{METRIC}?{query}")
    bearer = os.environ.get("RAG_METRICS_BEARER")
    cookie = os.environ.get("RAG_METRICS_COOKIE")
    if bearer:
        request.add_header("Authorization", f"Bearer {bearer}")
    if cookie:
        request.add_header("Cookie", cookie)
    try:
        with opener(request, timeout=15) as response:
            body = json.load(response)
    except urllib.error.HTTPError as error:
        if error.code == 404:  # Micrometer answers 404 until the tag has recorded something
            return 0, 0.0, 0.0
        raise
    values = {m["statistic"]: m["value"] for m in body.get("measurements", [])}
    return int(values.get("COUNT", 0)), float(values.get("TOTAL_TIME", 0.0)), float(values.get("MAX", 0.0))


def snapshot(base_url, opener=urllib.request.urlopen):
    return {stage: read_timer(base_url, stage, opener) for stage in STAGES}


def delta(after, before):
    """Per-stage (count, total_seconds, max_seconds) recorded between two snapshots.

    MAX is a running maximum, so it is only meaningful if the stage's maximum grew in the window;
    otherwise it is reported as None.
    """
    result = {}
    for stage in STAGES:
        count, total, high = after.get(stage, (0, 0.0, 0.0))
        count0, total0, high0 = before.get(stage, (0, 0.0, 0.0))
        result[stage] = (count - count0, total - total0, high if high > high0 else None)
    return result


def table(rows):
    lines = [f"{'stage':<13}{'calls':>7}{'mean ms':>10}{'max ms':>10}{'total ms':>11}"]
    grand = 0.0
    for stage in STAGES:
        count, total, high = rows[stage]
        if count <= 0:
            continue
        grand += total
        high_text = f"{high * 1000:.0f}" if high is not None else "n/a"
        lines.append(f"{stage:<13}{count:>7}{total / count * 1000:>10.1f}{high_text:>10}{total * 1000:>11.0f}")
    lines.append(f"{'all stages':<13}{'':>7}{'':>10}{'':>10}{grand * 1000:>11.0f}")
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["snapshot", "report"])
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--out", help="snapshot: file to write")
    parser.add_argument("--since", help="report: snapshot file to subtract (default: totals since start)")
    args = parser.parse_args(argv)
    current = snapshot(args.base_url)
    if args.command == "snapshot":
        if not args.out:
            parser.error("snapshot needs --out")
        with open(args.out, "w") as handle:
            json.dump(current, handle)
        print(f"Saved {sum(v[0] for v in current.values())} recorded stage calls to {args.out}")
        return 0
    before = {}
    if args.since:
        with open(args.since) as handle:
            before = {stage: tuple(value) for stage, value in json.load(handle).items()}
    print(table(delta(current, before)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
