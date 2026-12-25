"""watch.sh against a stub docker command: what it reports, and what it leaves alone."""
import datetime
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "ops" / "watch.sh"
STUB = """#!/bin/sh
case "$1" in
  ps) if [ "$2" = -a ]; then printf '%b' "$STUB_PS"; else echo id; fi ;;
  logs) printf '%b' "$STUB_LOGS" ;;
  exec) [ "$STUB_ROW" != down ] || exit 1; echo "$STUB_ROW" ;;
esac
"""
HEALTHY = "frontend|running|Up 2 hours (healthy)\\ns3-init|exited|Exited (0) 2 hours ago\\n"
GOOD = '1.2.3.4 - - [x] "GET / HTTP/1.1" 200 500 "-" "UA" "-"\\n'
BAD = '1.2.3.4 - - [x] "GET / HTTP/1.1" 503 120 "-" "UA" "-"\\n'


class WatchTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name)
        (self.root / "docker").write_text(STUB)
        (self.root / "docker").chmod(0o755)
        self.backups = self.root / "backups"
        stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ-test")
        (self.backups / stamp).mkdir(parents=True)
        self.backup = self.backups / stamp

    def watch(self, ps=HEALTHY, logs=GOOD, row="0|f|NORMAL", *arguments):
        env = {"PATH": f"{self.root}:{os.environ['PATH']}", "HOME": str(self.root), "STUB_PS": ps, "STUB_LOGS": logs,
               "STUB_ROW": row}
        result = subprocess.run(["sh", str(SCRIPT), "--project", "p", "--backup-dir", str(self.backups),
                                 "--min-free-percent", "0", *arguments], env=env, capture_output=True, text=True, timeout=30)
        return result.returncode, result.stdout

    def test_a_healthy_stack_has_nothing_to_report(self):
        self.assertEqual((0, "p: nothing to report\n"), self.watch())

    def test_reports_each_problem(self):
        status, output = self.watch(
            "frontend|running|Up 1 hour (unhealthy)\\nredis|exited|Exited (1) 1 minute ago\\ns3-init|exited|Exited (2) 1 hour ago\\n",
            GOOD + BAD + BAD, "3|t|SUSPENDED")
        self.assertEqual(1, status)
        for line in ("frontend is unhealthy", "redis is exited", "s3-init is exited", "2 answers with a server error",
                     "3 files failed to index", "reached CHF 4", "operating mode SUSPENDED"):
            self.assertIn(line, output)

    def test_reports_a_missing_stack_database_or_backup(self):
        self.assertIn("No containers of p found", self.watch(ps="")[1])
        self.assertIn("The database does not answer", self.watch(row="down")[1])
        old = datetime.datetime.now().timestamp() - 9 * 86400
        os.utime(self.backup, (old, old))
        self.assertIn("more than 7 days old", self.watch()[1])
        self.backup.rmdir()
        self.assertIn("No backup in", self.watch()[1])

    def test_refuses_wrong_arguments(self):
        for arguments in (["--minutes", "x"], ["--minutes"], ["--unknown", "1"]):
            self.assertEqual(2, self.watch(HEALTHY, GOOD, "0|f|NORMAL", *arguments)[0], arguments)


if __name__ == "__main__":
    unittest.main()
