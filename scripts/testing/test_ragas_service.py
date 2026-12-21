"""Offline tests for the private RAGAS job service: authentication, validation, persistence and recovery.

The evaluation library is replaced by a stub, so nothing here calls a provider or needs the ragas package.
"""

import http.client
import importlib.util
import json
import os
import sys
import tempfile
import threading
import time
import types
import unittest
import uuid
from http.server import ThreadingHTTPServer
from pathlib import Path

SERVICE_PATH = Path(__file__).resolve().parents[2] / "rag-services" / "ragas-service" / "src" / "ragas_service.py"
TOKEN = "t" * 40
WORKSPACE = str(uuid.uuid4())
OTHER_WORKSPACE = str(uuid.uuid4())
RECORDS = [{"question": "q", "answer": "a", "contexts": ["c"], "ground_truth": "g"}]

DATA_DIRECTORY = tempfile.TemporaryDirectory()
os.environ["RAGAS_DATA_DIR"] = DATA_DIRECTORY.name
os.environ["RAGAS_API_TOKEN"] = TOKEN

STUB = types.ModuleType("infomaniak_ragas_eval")
STUB.fail = False


def _validate(records):
    if not all(isinstance(record, dict) and "question" in record for record in records):
        raise ValueError("invalid record")
    return records


def _evaluate(records):
    if STUB.fail:
        raise RuntimeError("provider said something private")
    return {"records": len(records), "faithfulness": 0.9}


STUB.validate_records = _validate
STUB.evaluate_records = _evaluate
sys.modules["infomaniak_ragas_eval"] = STUB

SPEC = importlib.util.spec_from_file_location("ragas_service", SERVICE_PATH)
SERVICE = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
SPEC.loader.exec_module(SERVICE)


class RagasServiceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), SERVICE.Handler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        DATA_DIRECTORY.cleanup()

    def setUp(self):
        STUB.fail = False

    def call(self, method, path, body=None, token=TOKEN):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        headers = {}
        if token is not None:
            headers["X-Ragas-Service-Token"] = token
        payload = None
        if body is not None:
            payload = body if isinstance(body, bytes) else json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
        connection.request(method, path, body=payload, headers=headers)
        response = connection.getresponse()
        data = response.read()
        connection.close()
        return response.status, json.loads(data) if data else None

    def submit(self, workspace=WORKSPACE, records=None):
        return self.call("POST", "/api/jobs", {"workspaceId": workspace, "dataset": "golden", "records": records or RECORDS})

    def wait_for(self, job_id, status):
        deadline = time.time() + 10
        while time.time() < deadline:
            _, job = self.call("GET", f"/api/jobs/{job_id}?workspaceId={WORKSPACE}")
            if job["status"] == status:
                return job
            time.sleep(0.05)
        self.fail(f"job {job_id} never reached {status}")

    def test_health_needs_no_token_but_everything_else_does(self):
        self.assertEqual(self.call("GET", "/health", token=None)[0], 200)
        self.assertEqual(self.call("GET", "/api/jobs", token=None)[0], 401)
        self.assertEqual(self.call("GET", "/api/jobs", token="wrong")[0], 401)
        self.assertEqual(self.call("POST", "/api/jobs", {"workspaceId": WORKSPACE}, token=None)[0], 401)

    def test_a_submitted_job_completes_and_keeps_its_report(self):
        status, job = self.submit()
        self.assertEqual(status, 202)
        self.assertEqual(job["recordCount"], 1)
        self.assertNotIn("datasetSha256", job)
        done = self.wait_for(job["id"], "COMPLETED")
        self.assertEqual(done["report"], {"records": 1, "faithfulness": 0.9})
        self.assertTrue((Path(DATA_DIRECTORY.name) / f"{job['id']}.json").is_file())

    def test_a_failed_evaluation_exposes_only_the_error_class(self):
        STUB.fail = True
        _, job = self.submit()
        failed = self.wait_for(job["id"], "FAILED")
        self.assertEqual(failed["error"], "RuntimeError")
        self.assertNotIn("private", json.dumps(failed))

    def test_jobs_are_visible_only_inside_their_workspace(self):
        _, job = self.submit()
        self.wait_for(job["id"], "COMPLETED")
        self.assertEqual(self.call("GET", f"/api/jobs/{job['id']}?workspaceId={OTHER_WORKSPACE}")[0], 404)
        _, own = self.call("GET", f"/api/jobs?workspaceId={WORKSPACE}")
        _, other = self.call("GET", f"/api/jobs?workspaceId={OTHER_WORKSPACE}")
        self.assertIn(job["id"], [item["id"] for item in own])
        self.assertNotIn(job["id"], [item["id"] for item in other])

    def test_invalid_requests_are_refused_without_creating_a_job(self):
        before = len(list(Path(DATA_DIRECTORY.name).glob("*.json")))
        cases = [
            {"workspaceId": "not-a-uuid", "dataset": "golden", "records": RECORDS},
            {"workspaceId": WORKSPACE, "dataset": "", "records": RECORDS},
            {"workspaceId": WORKSPACE, "dataset": "x" * 121, "records": RECORDS},
            {"workspaceId": WORKSPACE, "dataset": "golden", "records": []},
            {"workspaceId": WORKSPACE, "dataset": "golden", "records": [{"no": "question"}]},
            ["not", "an", "object"],
        ]
        for body in cases:
            with self.subTest(body=str(body)[:60]):
                self.assertEqual(self.call("POST", "/api/jobs", body)[0], 400)
        self.assertEqual(len(list(Path(DATA_DIRECTORY.name).glob("*.json"))), before)

    def test_a_missing_or_malformed_body_is_refused(self):
        self.assertEqual(self.call("POST", "/api/jobs", b"{broken")[0], 400)
        self.assertEqual(self.call("POST", "/api/jobs", b"")[0], 400)

    def test_a_chunked_body_is_accepted(self):
        body = json.dumps({"workspaceId": WORKSPACE, "dataset": "golden", "records": RECORDS}).encode("utf-8")
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        connection.request("POST", "/api/jobs", body=iter([body[:10], body[10:]]), encode_chunked=True,
                           headers={"X-Ragas-Service-Token": TOKEN, "Content-Type": "application/json"})
        response = connection.getresponse()
        self.assertEqual(response.status, 202)
        response.read()
        connection.close()

    def test_unknown_paths_and_job_ids_are_not_found(self):
        self.assertEqual(self.call("GET", "/api/jobs/not-a-uuid")[0], 404)
        self.assertEqual(self.call("GET", f"/api/jobs/{uuid.uuid4()}")[0], 404)
        self.assertEqual(self.call("GET", "/nothing")[0], 404)
        self.assertEqual(self.call("POST", "/nothing", {})[0], 404)

    def test_interrupted_jobs_fail_on_restart_and_finished_ones_stay(self):
        queued, running, completed = (str(uuid.uuid4()) for _ in range(3))
        for job_id, status in ((queued, "QUEUED"), (running, "RUNNING"), (completed, "COMPLETED")):
            SERVICE.save_job({"id": job_id, "workspaceId": WORKSPACE, "status": status, "events": []})
        SERVICE.recover_queued_jobs()
        for job_id in (queued, running):
            job = json.loads(SERVICE.job_path(job_id).read_text(encoding="utf-8"))
            self.assertEqual((job["status"], job["error"]), ("FAILED", "ServiceRestarted"))
        self.assertEqual(json.loads(SERVICE.job_path(completed).read_text(encoding="utf-8"))["status"], "COMPLETED")

    def test_updating_an_unknown_job_raises(self):
        with self.assertRaises(KeyError):
            SERVICE.update_job(str(uuid.uuid4()), status="RUNNING")


if __name__ == "__main__":
    unittest.main()
