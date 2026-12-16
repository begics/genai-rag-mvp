import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("retry-on-rate-limit.sh")


def run(command, attempts="3", cwd=None, **extra_env):
    env = dict(os.environ, RETRY_ATTEMPTS=attempts, RETRY_DELAY_SECONDS="0")
    env.pop("MAVEN_ARGS", None)
    env.pop("MVNW_REPOURL", None)
    env.update(extra_env)
    return subprocess.run(["sh", str(SCRIPT), "sh", "-c", command],
                          capture_output=True, text=True, env=env, cwd=cwd)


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

    def test_retries_use_the_mirror_but_the_first_attempt_does_not(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / ".mvn").mkdir()
            (root / ".mvn" / "mirror-settings.xml").write_text("<settings/>")
            seen = root / "seen"
            command = (f'echo "args=[$MAVEN_ARGS] repo=[$MVNW_REPOURL]" >> {seen}; '
                       f"if [ $(wc -l < {seen}) -lt 2 ]; then echo 'due to status 429'; exit 1; fi")
            result = run(command, cwd=root)
            self.assertEqual(result.returncode, 0)
            first, second = seen.read_text().splitlines()
            self.assertEqual(first, "args=[] repo=[]")
            self.assertIn("-s .mvn/mirror-settings.xml", second)
            self.assertIn("googleapis.com/maven2", second)

    def test_mirror_settings_are_appended_to_the_runners_maven_args(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / ".mvn").mkdir()
            (root / ".mvn" / "mirror-settings.xml").write_text("<settings/>")
            seen = root / "seen"
            command = (f'echo "[$MAVEN_ARGS]" >> {seen}; '
                       f"if [ $(wc -l < {seen}) -lt 2 ]; then echo 'due to status 429'; exit 1; fi")
            result = run(command, cwd=root, MAVEN_ARGS="-ntp")
            self.assertEqual(result.returncode, 0)
            self.assertEqual(seen.read_text().splitlines(),
                             ["[-ntp]", "[-ntp -s .mvn/mirror-settings.xml]"])

    def test_a_callers_own_settings_file_is_not_replaced(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / ".mvn").mkdir()
            (root / ".mvn" / "mirror-settings.xml").write_text("<settings/>")
            seen = root / "seen"
            command = (f'echo "[$MAVEN_ARGS]" >> {seen}; '
                       f"if [ $(wc -l < {seen}) -lt 2 ]; then echo 'due to status 429'; exit 1; fi")
            result = run(command, cwd=root, MAVEN_ARGS="-ntp -s custom.xml")
            self.assertEqual(result.returncode, 0)
            self.assertEqual(seen.read_text().splitlines(), ["[-ntp -s custom.xml]"] * 2)

    def test_retries_without_a_mirror_file_keep_the_environment(self):
        with tempfile.TemporaryDirectory() as directory:
            seen = Path(directory) / "seen"
            command = (f'echo "[$MAVEN_ARGS]" >> {seen}; '
                       f"if [ $(wc -l < {seen}) -lt 2 ]; then echo 'due to status 429'; exit 1; fi")
            result = run(command, cwd=directory)
            self.assertEqual(result.returncode, 0)
            self.assertEqual(seen.read_text().splitlines(), ["[]", "[]"])


if __name__ == "__main__":
    unittest.main()
