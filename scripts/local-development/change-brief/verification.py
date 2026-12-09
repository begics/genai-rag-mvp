"""Run the fixed stubbed browser suite without host credentials or network."""

import re
import subprocess
from uuid import uuid4


def frontend_runner(image):
    if re.fullmatch(r"sha256:[0-9a-f]{64}", image) is None:
        raise ValueError("Use the immutable ID of a preprovisioned browser test image.")

    def run(worktree, revision):
        result = {"suite": "frontend", "target": "stub", "revision": revision,
                  "executed": 0, "passed": False}
        name = f"crew-browser-{uuid4().hex}"
        try:
            process = subprocess.run(
                ["docker", "run", "--rm", "--name", name, "--pull=never", "--network=none",
                 "--cap-drop=ALL", "--security-opt=no-new-privileges", "--pids-limit=256",
                 "--memory=4g", "--cpus=2", "--user=1000:1000", "--entrypoint=/bin/sh",
                 "--mount", f"type=bind,source={worktree},target=/candidate,readonly", image,
                 "-ec", 'mkdir /tmp/crew-src; cp -R /candidate/. /tmp/crew-src; '
                 'cd /tmp/crew-src; sh scripts/testing/test.sh frontend -o'],
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=600,
            )
            totals = re.findall(rb"(?m)^\[INFO\] Tests run: (\d+), Failures: (\d+), "
                                rb"Errors: (\d+), Skipped: (\d+)\s*$", process.stdout)
            if totals:
                count, failures, errors, skipped = map(int, totals[-1])
                result["executed"] = max(0, count - skipped)
                result["passed"] = (process.returncode == failures == errors == 0
                                    and result["executed"] > 0)
            result["exit_code"] = process.returncode
        except (OSError, subprocess.TimeoutExpired):
            result["error"] = "Browser runner unavailable or timed out."
        finally:
            try:
                subprocess.run(["docker", "rm", "-f", name], stdout=subprocess.DEVNULL,
                               stderr=subprocess.DEVNULL, timeout=15)
            except (OSError, subprocess.TimeoutExpired):
                pass
        return result

    return run