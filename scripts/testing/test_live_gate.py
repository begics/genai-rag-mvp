"""The live gate must never start a paid suite without consent. It runs here against a stub test.sh, in a copy."""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).parent
STUB = """#!/bin/sh
if [ "$2" = "--dry-run" ]; then
  case "$3" in
    paid) echo "Cost category: PAID" ;;
    free) echo "Cost category: FREE" ;;
    *) exit 1 ;;
  esac
  exit 0
fi
echo "$2" >> "$STUB_CALLS"
echo "USAGE run=stub"
"""


class LiveGateTest(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        scripts = self.root / "scripts" / "testing"
        scripts.mkdir(parents=True)
        shutil.copy(HERE / "live-gate.sh", scripts)
        (scripts / "test.sh").write_text(STUB)
        (self.root / ".env").touch()
        (self.root / "live-settings").touch()
        self.calls = self.root / "calls"

    def gate(self, suites, consent=None):
        env = {"PATH": os.environ["PATH"], "RAG_LIVE_SUITES": suites, "RAG_LIVE_ENV_FILE": "live-settings",
               "RAG_USAGE_RUN_ID": "test", "STUB_CALLS": str(self.calls), "TMPDIR": str(self.root)}
        if consent is not None:
            env["RAG_CONFIRM_PAID_EVALUATION"] = consent
        result = subprocess.run(["sh", str(self.root / "scripts/testing/live-gate.sh")], env=env,
                                capture_output=True, text=True, timeout=30)
        return result, self.calls.read_text().split() if self.calls.exists() else []

    def test_refuses_a_paid_suite_without_consent(self):
        for consent in (None, "", "yes", "1"):
            result, calls = self.gate("free paid", consent)
            self.assertEqual(2, result.returncode, consent)
            self.assertIn("Refusing paid provider evaluations", result.stderr)
            self.assertEqual([], calls)

    def test_runs_paid_suites_with_consent_and_free_suites_without(self):
        result, calls = self.gate("paid", "YES")
        self.assertEqual((0, ["paid"]), (result.returncode, calls), result.stderr)
        self.calls.unlink()
        result, calls = self.gate("free")
        self.assertEqual((0, ["free"]), (result.returncode, calls), result.stderr)

    def test_refuses_an_unknown_suite(self):
        result, calls = self.gate("free unknown", "YES")
        self.assertEqual((2, []), (result.returncode, calls))


if __name__ == "__main__":
    unittest.main()
