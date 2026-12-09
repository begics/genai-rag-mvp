"""Build and optionally verify a candidate from approved issue text and files."""

import argparse
import json
from pathlib import Path

from delivery import DeliveryFlow, ROOTS
from transport import CopilotLLM
from verification import frontend_runner


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--branch", required=True, help="New branch under crew/.")
    parser.add_argument("--issue", required=True, help="Approved text, not a path.")
    parser.add_argument("--frontend-image", help="Trusted local offline browser test image ID.")
    parser.add_argument("--authorize-copilot", action="store_true",
                        help="Send the issue and granted source to GitHub Copilot.")
    for role in ROOTS:
        parser.add_argument(f"--{role}-file", action="append", default=[])
    args = parser.parse_args()
    if not args.authorize_copilot:
        parser.error("Explicit per-run Copilot consent is required.")

    def run_role(role, messages, schema):
        return CopilotLLM(role, authorized=True).call(messages, response_model=schema)

    grants = {role: getattr(args, f"{role}_file") for role in ROOTS}
    runner = frontend_runner(args.frontend_image) if args.frontend_image else None
    result = DeliveryFlow(args.issue, run_role=run_role, repo=args.repo,
                          branch=args.branch, grants=grants, runner=runner).kickoff()
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()