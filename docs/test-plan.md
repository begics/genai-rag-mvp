# Test plan: JUnit RAG evaluations and environment gates

The test runner is Maven/JUnit 5. The default `./mvnw -B test` run stays
deterministic and excludes live application evaluations. Browser and provider
evaluations require a running local or designated pre-production application
and are opt-in. The manual pre-push gate is not installed as a Git hook.

## Tiers

### Tier 0: baseline local checks

- Run `./mvnw -B test` and `./mvnw -B -Pload test`. The load regression uses
  stubbed adapters and makes no network or paid AI calls.
- Run `./mvnw -B -Pall verify` (needs Docker) for the Testcontainers suites,
  including the full-context pipeline test, and the JaCoCo coverage floors
  (85 % lines / 65 % branches for `rag-service`; 73 % / 56 % without `-Pall`).
  The HTML report is under `rag-services/rag-service/target/site/jacoco/`.
- Validate the base and test-environment Compose configurations with
  `docker compose config --quiet`.
- The isolated JUnit evaluation module also has deterministic offline tests,
  run by the default Maven reactor. Live suites are excluded unless the
  `evaluation` profile is enabled.

### Tier 1: local `dev_test` smoke

Start the local `dev_test` stack with its Ollama/llama.cpp configuration, then
run:

```sh
sh scripts/testing/install-playwright-browser.sh
sh scripts/testing/test.sh eval rag-local
sh scripts/testing/test.sh eval ollama-context
sh scripts/testing/test.sh eval local-model-browser
```

These authenticated suites check local provider routing before creating test
data, and clean up their temporary workspaces and uploads. The context-browser
suite does not make an inference request; the browser smoke does. Avoid
concurrent use of the local models because they share Apple Silicon memory.
The RAG smoke checks direct and paraphrased fact retrieval, answers that need
evidence from multiple documents, source citations, and abstention without
unrelated citations. Default offline evaluation tests also exercise corpus and
question-data validation, provider-routing guards, and loopback URL restrictions.

### Tier 2: local deep evaluations

Select the suite that matches the changed subsystem:

| Area | Command |
| --- | --- |
| Document ingestion, Docling, OCR, screening | `sh scripts/testing/test.sh eval hslu-local` |
| Retrieval and answer quality with RAGAS | `sh scripts/testing/run-local-hslu-ragas.sh` |
| Agent planning and document comparison | `sh scripts/testing/test.sh eval agent-local` |

The HSLU corpus uses the checked-in manifest under
`tests/evaluation-documents/hslu/`. The RAGAS command also includes synthetic
error cases, writes results under ignored `tests/results/ragas/`, and requires
the optional local MLX RAGAS setup. It may take several minutes.

`sh scripts/testing/pre-push-dev-test.sh` selects baseline, smoke, and matching
deep suites based on changed paths. Tier 1+ environment/inference checks are
best-effort warnings; this script does not enforce a Git push.

### Tier 3: provider-backed and pre-production smoke

Local Infomaniak evaluation uses the isolated `dev_test_2` Compose project and
may incur provider charges:

```sh
sh scripts/testing/environment-test.sh dev_test_2
```

For the designated pre-production VM, run
`sh scripts/testing/environment-test.sh preprod_test` only after a deployment
already exists. The script opens a loopback-only SSH tunnel, temporarily
allows the exact callback URI in Keycloak, checks Infomaniak routing, and
removes the temporary workspace and upload. It does not deploy or change the
VM's services. Provider usage is bounded but billable.

Additional opt-in JUnit suites are selected with
`sh scripts/testing/test.sh eval <suite>`: `rag-live`, `agent-live`,
`hslu-live`, and `preprod-smoke`. Review their target environment and possible
provider cost before running.

## LangSmith tracing

LangSmith is optional. Set `LANGSMITH_API_KEY` and, optionally,
`LANGSMITH_PROJECT` in an ignored environment file, then use
`compose.langsmith.yaml` instead of `compose.langfuse.yaml`. The overlay enables
the Spring profile and sends OTLP traces to LangSmith. Do not combine both
tracing overlays. Default Maven tests and CI require no LangSmith credentials
and send no traces to LangSmith.
