#!/usr/bin/env python3
"""Private persistent job runner for Infomaniak-backed RAGAS evaluation."""

import hashlib
import hmac
import json
import os
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from infomaniak_ragas_eval import evaluate_records, validate_records


DATA_DIRECTORY = Path(os.environ.get("RAGAS_DATA_DIR", "/data"))
MAX_BODY_BYTES = 20 * 1024 * 1024
MAX_RECORDS = 1000
TOKEN = os.environ.get("RAGAS_API_TOKEN", "").strip()
if len(TOKEN) < 32:
    raise SystemExit("RAGAS_API_TOKEN must be at least 32 characters")

DATA_DIRECTORY.mkdir(parents=True, exist_ok=True)
EXECUTOR = ThreadPoolExecutor(max_workers=1, thread_name_prefix="ragas-evaluation")
JOB_LOCK = threading.Lock()


def timestamp() -> str:
    return datetime.now(timezone.utc).isoformat()


def job_path(job_id: str) -> Path:
    return DATA_DIRECTORY / f"{job_id}.json"


def save_job(job: dict[str, object]) -> None:
    path = job_path(str(job["id"]))
    temporary = path.with_suffix(".tmp")
    temporary.write_text(
        json.dumps(job, indent=2, ensure_ascii=False, allow_nan=False) + "\n",
        encoding="utf-8",
    )
    temporary.replace(path)


def public_job(job: dict[str, object]) -> dict[str, object]:
    return {
        key: job[key]
        for key in (
            "id",
            "workspaceId",
            "dataset",
            "status",
            "createdAt",
            "startedAt",
            "finishedAt",
            "recordCount",
            "events",
            "report",
            "error",
        )
        if key in job
    }


def update_job(job_id: str, **changes: object) -> dict[str, object]:
    with JOB_LOCK:
        path = job_path(job_id)
        if not path.is_file():
            raise KeyError(job_id)
        job = json.loads(path.read_text(encoding="utf-8"))
        job.update(changes)
        save_job(job)
        return job


def run_job(job_id: str, records: list[dict[str, object]]) -> None:
    update_job(
        job_id,
        status="RUNNING",
        startedAt=timestamp(),
        events=[{"at": timestamp(), "message": "Infomaniak RAGAS evaluation started."}],
    )
    try:
        report = evaluate_records(records)
        update_job(
            job_id,
            status="COMPLETED",
            finishedAt=timestamp(),
            report=report,
            events=[
                {"at": timestamp(), "message": "Infomaniak RAGAS evaluation completed."}
            ],
        )
    except Exception as failure:
        update_job(
            job_id,
            status="FAILED",
            finishedAt=timestamp(),
            error=type(failure).__name__,
            events=[
                {"at": timestamp(), "message": "Infomaniak RAGAS evaluation failed."}
            ],
        )


class Handler(BaseHTTPRequestHandler):
    server_version = "RagasEvaluationService/1.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, _format: str, *args: object) -> None:
        print(f"{self.address_string()} - {args}", flush=True)

    def send_json(self, status: int, value: object) -> None:
        body = json.dumps(value, ensure_ascii=False, allow_nan=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def authorized(self) -> bool:
        presented = self.headers.get("X-Ragas-Service-Token", "")
        return bool(presented) and hmac.compare_digest(TOKEN, presented)

    def read_json(self) -> object:
        transfer_encoding = self.headers.get("Transfer-Encoding", "").lower()
        if transfer_encoding:
            if transfer_encoding != "chunked":
                raise ValueError("unsupported transfer encoding")
            chunks = []
            total = 0
            while True:
                line = self.rfile.readline(8193)
                if not line.endswith(b"\r\n") or len(line) > 8192:
                    raise ValueError("invalid chunk")
                size_text = line[:-2].split(b";", 1)[0]
                try:
                    size = int(size_text, 16)
                except ValueError as error:
                    raise ValueError("invalid chunk size") from error
                if size == 0:
                    if self.rfile.readline(3) != b"\r\n":
                        raise ValueError("invalid chunk trailer")
                    break
                total += size
                if total > MAX_BODY_BYTES:
                    raise ValueError("request body too large")
                chunk = self.rfile.read(size)
                if len(chunk) != size or self.rfile.read(2) != b"\r\n":
                    raise ValueError("invalid chunk body")
                chunks.append(chunk)
            raw = b"".join(chunks)
        else:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > MAX_BODY_BYTES:
                raise ValueError("invalid body length")
            raw = self.rfile.read(length)
            if len(raw) != length:
                raise ValueError("incomplete body")
        return json.loads(raw.decode("utf-8"))

    def do_GET(self) -> None:
        parsed = urlsplit(self.path)
        if parsed.path == "/health":
            self.send_json(200, {"status": "UP"})
            return
        if not self.authorized():
            self.send_json(401, {"error": "unauthorized"})
            return
        if parsed.path == "/api/jobs":
            query = parse_qs(parsed.query)
            workspace_id = query.get("workspaceId", [None])[0]
            jobs = []
            for path in sorted(
                DATA_DIRECTORY.glob("*.json"), key=lambda item: item.stat().st_mtime, reverse=True
            )[:50]:
                try:
                    job = json.loads(path.read_text(encoding="utf-8"))
                except (OSError, json.JSONDecodeError):
                    continue
                if workspace_id is None or job.get("workspaceId") == workspace_id:
                    jobs.append(public_job(job))
            self.send_json(200, jobs)
            return
        if parsed.path.startswith("/api/jobs/"):
            job_id = parsed.path.removeprefix("/api/jobs/")
            try:
                uuid.UUID(job_id)
            except ValueError:
                self.send_json(404, {"error": "job not found"})
                return
            query = parse_qs(parsed.query)
            workspace_id = query.get("workspaceId", [None])[0]
            try:
                job = json.loads(job_path(job_id).read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError, ValueError):
                self.send_json(404, {"error": "job not found"})
                return
            if workspace_id and job.get("workspaceId") != workspace_id:
                self.send_json(404, {"error": "job not found"})
                return
            self.send_json(200, public_job(job))
            return
        self.send_json(404, {"error": "not found"})

    def do_POST(self) -> None:
        if urlsplit(self.path).path != "/api/jobs":
            self.send_json(404, {"error": "not found"})
            return
        if not self.authorized():
            self.send_json(401, {"error": "unauthorized"})
            return
        try:
            request = self.read_json()
            if not isinstance(request, dict):
                raise ValueError("request must be an object")
            workspace_id = request.get("workspaceId")
            dataset = request.get("dataset")
            records = request.get("records")
            if (
                not isinstance(workspace_id, str)
                or not workspace_id.strip()
                or not isinstance(dataset, str)
                or not dataset.strip()
                or len(dataset) > 120
                or not isinstance(records, list)
                or not records
                or len(records) > MAX_RECORDS
            ):
                raise ValueError("invalid evaluation request")
            uuid.UUID(workspace_id)
            digest = hashlib.sha256(
                json.dumps(records, sort_keys=True, ensure_ascii=False).encode("utf-8")
            ).hexdigest()
            validated = validate_records(records)
            job = {
                "id": str(uuid.uuid4()),
                "workspaceId": workspace_id,
                "dataset": dataset,
                "datasetSha256": digest,
                "status": "QUEUED",
                "createdAt": timestamp(),
                "startedAt": None,
                "finishedAt": None,
                "recordCount": len(validated),
                "events": [{"at": timestamp(), "message": "Evaluation queued."}],
            }
            save_job(job)
            EXECUTOR.submit(run_job, str(job["id"]), validated)
            self.send_json(202, public_job(job))
        except (ValueError, json.JSONDecodeError, SystemExit):
            self.send_json(400, {"error": "invalid evaluation request"})


def recover_queued_jobs() -> None:
    for path in DATA_DIRECTORY.glob("*.json"):
        try:
            job = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
        if job.get("status") in {"QUEUED", "RUNNING"}:
            job["status"] = "FAILED"
            job["finishedAt"] = timestamp()
            job["error"] = "ServiceRestarted"
            job["events"] = [
                *job.get("events", []),
                {"at": timestamp(), "message": "Evaluation interrupted by service restart."},
            ]
            save_job(job)


if __name__ == "__main__":
    recover_queued_jobs()
    server = ThreadingHTTPServer(
        ("0.0.0.0", int(os.environ.get("RAGAS_PORT", "8080"))), Handler
    )
    print("RAGAS evaluation service ready.", flush=True)
    server.serve_forever()
