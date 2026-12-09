"""Operator-owned live verification protocol; never executes candidate tests."""

import argparse
import json
import os
import re
import subprocess
from pathlib import Path


def live_runner(executable, suite, approved_revision, *, paid=False):
    path = Path(executable)
    if (not path.is_absolute() or suite not in {"test-users", "browser-live"}
            or not re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", approved_revision)
            or (suite == "browser-live" and not paid)):
        raise ValueError("Live verification requires a trusted absolute runner path, suite, "
                         "exact candidate revision and separate approval for browser-live.")
    used = False

    def run(revision):
        nonlocal used
        result = {"suite": suite, "target": "dev_test_2", "revision": revision,
                  "executed": 0, "passed": False}
        if used or revision != approved_revision:
            return dict(result, error="No unused live approval for this revision.")
        used = True
        try:
            process = subprocess.run([str(path), suite, "dev_test_2", revision],
                                     env=dict(os.environ, RAG_CONFIRM_PAID_EVALUATION=
                                              "YES" if suite == "browser-live" and paid else "NO"),
                                     cwd=path.parent, capture_output=True, timeout=600,
                                     check=True)
            report = json.loads(process.stdout)
            if (not isinstance(report, dict) or report.get("suite") != suite
                    or report.get("target") != "dev_test_2"
                    or report.get("revision_before") != revision
                    or report.get("revision_after") != revision
                    or type(report.get("executed")) is not int or report["executed"] <= 0
                    or type(report.get("passed")) is not bool):
                return dict(result, error="Invalid live evidence or deployment mismatch.")
            return dict(result, executed=report["executed"], passed=report["passed"])
        except (OSError, subprocess.SubprocessError, ValueError):
            return dict(result, error="Trusted live runner failed or returned invalid evidence.")

    return run


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--trusted-runner", required=True)
    parser.add_argument("--suite", choices=("test-users", "browser-live"), required=True)
    parser.add_argument("--approve-revision", required=True)
    parser.add_argument("--authorize-paid-inference", action="store_true")
    parser.add_argument("--candidate-report", type=Path, help="Operator-owned delivery JSON.")
    parser.add_argument("--repo", type=Path, help="Repository containing the delivery branch.")
    parser.add_argument("--authorize-copilot", action="store_true",
                        help="Send the candidate diff, design and evidence for a fresh review.")
    args = parser.parse_args()
    if args.candidate_report and not (args.repo and args.authorize_copilot):
        parser.error("Verdict updates require --repo and explicit --authorize-copilot.")
    try:
        run = live_runner(args.trusted_runner, args.suite, args.approve_revision,
                          paid=args.authorize_paid_inference)
        if args.candidate_report:
            from live_review import copilot_review, update_verdict

            report = json.loads(args.candidate_report.read_text())
            result = update_verdict(args.repo, report, args.approve_revision, args.suite,
                                    run, copilot_review)
            print(json.dumps(result, indent=2))
            return 0 if result["ready"] else 1
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as exc:
        parser.error(str(exc))
    evidence = run(args.approve_revision)
    print(json.dumps(evidence, indent=2))
    return 0 if evidence["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())