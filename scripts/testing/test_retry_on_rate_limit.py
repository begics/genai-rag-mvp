import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("retry-on-rate-limit.sh")


def run(command, attempts="3"):
    env = dict(os.environ, RETRY_ATTEMPTS=attempts, RETRY_DELAY_SECONDS="0")
    return subprocess.run(["sh", str(SCRIPT), "sh", "-c", command],
                          capture_output=True, text=True, env=env)


class RetryOnRateLimitTest(unittest.TestCase):
    def test_success_runs_once(self):
        result = run("echo built")
        self.assertEqual(result.returncode, 0)
        self.assertEqual(result.stdout.count("built"), 1)

    def test_failure_without_rate_limit_is_not_retried(self):
        with tempfile.TemporaryDirectory() as directory:
            counter = Path(directory) / "runs"
            result = run(f"echo run >> {counter}; echo 'Tests run: 3, Failures: 1'; exit 7")
            self.assertEqual(result.returncode, 7)
            self.assertEqual(counter.read_text().count("run"), 1)

    def test_rate_limited_failure_is_retried_until_it_passes(self):
        with tempfile.TemporaryDirectory() as directory:
            counter = Path(directory) / "runs"
            command = (f"echo run >> {counter}; "
                       f"if [ $(wc -l < {counter}) -lt 3 ]; then "
                       "echo 'GET request failed (attempt 4 of 4) due to status 429'; exit 1; fi; "
                       "echo built")
            result = run(command)
            self.assertEqual(result.returncode, 0)
            self.assertEqual(counter.read_text().count("run"), 3)
            self.assertIn("retrying", result.stderr)

    def test_gives_up_after_the_configured_attempts(self):
        with tempfile.TemporaryDirectory() as directory:
            counter = Path(directory) / "runs"
            command = (f"echo run >> {counter}; "
                       "echo 'Server returned HTTP response code: 429 for URL: https://repo.maven.apache.org/x'; "
                       "exit 1")
            result = run(command, attempts="2")
            self.assertEqual(result.returncode, 1)
            self.assertEqual(counter.read_text().count("run"), 2)
            self.assertIn("after 2 attempts", result.stderr)


if __name__ == "__main__":
    unittest.main()
