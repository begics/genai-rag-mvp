#!/usr/bin/env python3
"""Submit a RAGAS records file to the local persistent service and wait for it."""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset-name", required=True)
    parser.add_argument(
        "--workspace-id", default="00000000-0000-0000-0000-000000000001"
    )
    return parser.parse_args()


def request(method: str, path: str, payload: object | None = None) -> object:
    body = None if payload is None else json.dumps(payload).encode("utf-8")
    headers = {"X-Ragas-Service-Token": os.environ["RAGAS_API_TOKEN"]}
    if body is not None:
        headers["Content-Type"] = "application/json"
    request_value = urllib.request.Request(
        "http://127.0.0.1:8080" + path, data=body, headers=headers, method=method
    )
    with urllib.request.urlopen(request_value, timeout=30) as response:
        return json.load(response)


def main() -> None:
    args = parse_args()
    uuid.UUID(args.workspace_id)
    records = json.load(sys.stdin)
    if isinstance(records, dict):
        records = records.get("records")
    job = request(
        "POST",
        "/api/jobs",
        {
            "workspaceId": args.workspace_id,
            "dataset": args.dataset_name,
            "records": records,
        },
    )
    job_id = job["id"]
    print(f"RAGAS job {job_id} queued.", file=sys.stderr, flush=True)
    for _ in range(900):
        state = request(
            "GET", f"/api/jobs/{job_id}?workspaceId={args.workspace_id}"
        )
        if state["status"] in {"COMPLETED", "FAILED"}:
            if state["status"] != "COMPLETED":
                print(
                    f"RAGAS job {job_id} failed: {state.get('error', 'unknown')}",
                    file=sys.stderr,
                )
                raise SystemExit(1)
            json.dump(state["report"], sys.stdout, indent=2, ensure_ascii=False)
            sys.stdout.write("\n")
            return
        time.sleep(2)
    raise SystemExit("RAGAS job timed out")


if __name__ == "__main__":
    try:
        main()
    except (KeyError, urllib.error.URLError, json.JSONDecodeError) as error:
        print(f"Could not submit RAGAS evaluation: {error}", file=sys.stderr)
        raise SystemExit(1)
