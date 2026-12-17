import importlib.util
import io
import json
import os
import pathlib
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

spec = importlib.util.spec_from_file_location("stage_split", pathlib.Path(__file__).with_name("stage-split.py"))
stage_split = importlib.util.module_from_spec(spec)
spec.loader.exec_module(stage_split)

DATA = {"search": (4, 0.4, 0.2), "answer": (2, 3.0, 2.0)}  # count, total seconds, max seconds
SEEN = []


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802
        SEEN.append(self.headers.get("Authorization"))
        stage = self.path.split("tag=stage%3A")[1]
        if stage not in DATA:
            self.send_response(404)
            self.end_headers()
            return
        count, total, high = DATA[stage]
        body = json.dumps({"measurements": [{"statistic": "COUNT", "value": count},
                                            {"statistic": "TOTAL_TIME", "value": total},
                                            {"statistic": "MAX", "value": high}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


class StageSplitTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = HTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def test_reads_means_and_treats_missing_stages_as_zero(self):
        os.environ["RAG_METRICS_BEARER"] = "token-for-test"
        try:
            current = stage_split.snapshot(self.base)
        finally:
            del os.environ["RAG_METRICS_BEARER"]
        self.assertEqual((4, 0.4, 0.2), current["search"])
        self.assertEqual((0, 0.0, 0.0), current["rerank"])
        self.assertIn("Bearer token-for-test", SEEN)
        text = stage_split.table(stage_split.delta(current, {}))
        self.assertIn("search", text)
        self.assertIn("100.0", text)  # 0.4 s / 4 calls
        self.assertNotIn("rerank", text)

    def test_delta_subtracts_the_earlier_snapshot_and_hides_an_unchanged_maximum(self):
        after = {"search": (6, 0.9, 0.3), "answer": (2, 3.0, 2.0)}
        before = {"search": (4, 0.4, 0.2), "answer": (2, 3.0, 2.0)}
        rows = stage_split.delta(after, before)
        self.assertEqual(2, rows["search"][0])
        self.assertAlmostEqual(0.5, rows["search"][1])
        self.assertEqual(0.3, rows["search"][2])
        self.assertEqual(0, rows["answer"][0])
        self.assertIsNone(rows["answer"][2])

    def test_snapshot_and_report_round_trip_through_a_file(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "before.json"
            self.assertEqual(0, stage_split.main(["snapshot", "--base-url", self.base, "--out", str(path)]))
            out = io.StringIO()
            import contextlib
            with contextlib.redirect_stdout(out):
                stage_split.main(["report", "--base-url", self.base, "--since", str(path)])
        self.assertEqual("", "\n".join(l for l in out.getvalue().splitlines() if l.startswith(("search", "answer"))))


if __name__ == "__main__":
    unittest.main()
