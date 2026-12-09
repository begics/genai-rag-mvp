### Live verification on `dev_test_2`

Run this from operator-controlled code, never from the candidate branch. Use a
separate clean checkout of a reviewed test commit, with its own `.env` and
`.env.dev_test_2`, Maven dependencies, local TLS, and Playwright for `browser-live`.
Do not share its working directory or credentials with coding agents.

After independently verifying that the deployed build came from the candidate
commit, record the revision and the actual Compose deployment in an operator-owned
JSON file outside candidate-controlled paths. Docker does not prove source provenance;
the operator attests that the recorded containers serve the candidate revision.
For the `containers` array, capture the inventory from the local Docker context:

```sh
cd /absolute/path/to/trusted/change-brief
python3 -c 'import json, pathlib, sys; from trusted_runner import snapshot; print(json.dumps(snapshot(pathlib.Path.cwd(), sys.argv[1])))' genai-rag-mvp-dev-test-2
```

Set `target` to `dev_test_2`, `project` to the actual Compose project name,
`revision` to the full candidate SHA, and `test_revision` to the full trusted
checkout SHA. Set `containers` to the array printed above. Recreate the record
after an intentional redeployment or restart; do not refresh it to bypass a mismatch.

```sh
export CREW_TRUSTED_TEST_REPO=/absolute/path/to/trusted-test-checkout
export CREW_DEPLOYMENT_MANIFEST=/absolute/path/to/operator-owned-manifest.json
python3 live.py --trusted-runner "$PWD/trusted_runner.py" \
  --suite test-users --approve-revision "$candidate_sha"
```

Make `trusted_runner.py` executable in the operator checkout. For `browser-live`,
also pass `--authorize-paid-inference`. The runner checks the recorded containers
before and after the suite, derives the HTTPS port from their Traefik container,
and counts fresh Surefire test cases. It does not deploy, infer the deployed commit
from a tag, or change the candidate.

### Update the CrewAI verdict

Save the JSON report from `cli.py` in an operator-owned location. Run the
following from the trusted CrewAI package with its locked dependencies:

```sh
uv run --frozen python live.py --trusted-runner "$PWD/trusted_runner.py" \
  --suite browser-live --approve-revision "$candidate_sha" \
  --authorize-paid-inference --authorize-copilot \
  --repo /absolute/path/to/delivery-repo --candidate-report /absolute/path/to/delivery.json \
  > live-verdict.json
```

Only authorize Copilot if the stored design and full candidate diff are approved
for hosted review. Use a different output file from the input report. The output
includes the new findings, blockers and live evidence. A verdict can be ready
only with a passing `browser-live` run, passing same-revision stub checks for
frontend changes, and no reviewer blockers. `test-users` provides evidence for
review but is not sufficient on its own. Exit status `1` means not ready when a
report is produced. This command does not repair, merge or deploy the candidate.