# Test plan: JUnit RAG evaluations and environment gates

The test runner is Maven/JUnit 5. The default `./mvnw -B test` run stays
deterministic and excludes live application evaluations. Browser and provider
evaluations require a running local or designated pre-production application
and are opt-in. The manual pre-push gate is not installed as a Git hook.

## Test layers

| Layer | Where | Runs in | Proves |
| --- | --- | --- | --- |
| Unit and MVC | `rag-services/rag-service/src/test`, untagged plus `security`, `error`, `negative` | `./mvnw test`, CI | Behavior of one class or controller with stubbed collaborators |
| Architecture | `ArchitectureTest` | `./mvnw test`, CI | Package boundaries and the `preparation` → `retrieval` → `generation` direction |
| Database integration | tag `integration` (Testcontainers, real Flyway migrations) | `-Pintegration` / `-Pall`, CI | SQL, constraints, and workspace scoping against PostgreSQL/pgvector |
| Pipeline context | `RagPipelineContextIntegrationTest`, tag `integration` | `-Pintegration` / `-Pall`, CI | The wired application takes a document from ingest through approval to a cited answer with offline models |
| Retrieval quality | `JdbcDocumentStoreIntegrationTest` with `retrieval-evaluation.json` | `-Pintegration` / `-Pall`, CI | Recall@5 and MRR floors on a five-case deterministic corpus |
| Coverage gate | JaCoCo in `verify` | `./mvnw verify`, CI | `rag-service` line and branch coverage stays above the floors in the root `pom.xml` |
| Frontend smoke | `FrontendSmokeTest`, tag `frontend` | `test.sh frontend`, CI | Pages render under the deployed CSP and send CSRF and workspace headers; the PWA manifest, icons, and offline shell work without caching API responses; backend is stubbed |
| Frontend image permissions | `scripts/testing/test-frontend-image-permissions.sh` | local Docker, CI image job | An unprivileged Nginx can read its configuration and serve shell assets even when the source archive uses restrictive file modes |
| Load regression | `RagServiceLoadTest`, tag `load` | `-Pload` / `-Pall`, CI | Concurrent queries with stubbed adapters |
| Live evaluations | `RagEvaluationTest`, tag `external-evaluation` | `test.sh eval <suite>`, manual | Real models, browser login, RAGAS; Tier 1–3 below |

Not covered automatically: the real Nginx proxy rules, live OIDC login, and
answer quality with real models. Those remain Tier 1–3 checks.

CI configures Maven Resolver to retry transient repository downloads up to
three times, with each retry wait capped at 30 seconds. It does not rerun
failed tests, change checksum policy, or apply to Docker image builds.

## Tiers

### Tier 0: baseline local checks

- Run `./mvnw -B test` and `./mvnw -B -Pload test`. The load regression uses
  stubbed adapters and makes no network or paid AI calls.
- Run `./mvnw -B -Pall verify` (needs Docker) for the Testcontainers suites,
  including the full-context pipeline test, and the JaCoCo coverage floors
  (85 % lines / 65 % branches for `rag-service`; 73 % / 56 % without `-Pall`).
  The HTML report is under `rag-services/rag-service/target/site/jacoco/`.
  Single-group profiles such as `-Pintegration` report coverage without
  enforcing the floors.
- Run `sh scripts/testing/test.sh frontend` for the browser smoke test of the
  demo, Files, and Assistant pages. It serves the static files with the Nginx
  security headers and a stubbed `/api/`, so it needs only a Playwright
  Chromium (`sh scripts/testing/install-playwright-browser.sh`), not a running
  stack. CI runs it in a job parallel to the Maven suite.
- Metadata and page-location tests exercise PPTX slide counts and structured PDF provenance,
  Unicode offsets, ambiguous and changed text, approval staging, PostgreSQL
  retrieval, source responses and narrow-screen disclosures. Before a release,
  additionally check real PDFs with scanned and blank pages and representative
  Office and image files: OCR, detected objects, and converter page references
  can be incomplete. Compare visible values with the originals and treat
  unknowns as unknown rather than zero.
- Validate the base and test-environment Compose configurations with
  `docker compose config --quiet`.
- The isolated JUnit evaluation module also has deterministic offline tests,
  run by the default Maven reactor. Live suites are excluded unless the
  `evaluation` profile is enabled.
- Evaluation cleanup checks that every job in the temporary workspace is
  terminal, even when usage reporting fails. Because the job-list API returns
  only recent jobs, a workspace with 20 or more listed jobs is retained for
  manual inspection; so is a workspace with an active or unknown job state.
  Reporting failures still fail the test and are not hidden by cleanup.

  ### Comparing performance safely

  Start with `./mvnw -B -Pload test`: the query load regression uses 256
  distinct synthetic questions at concurrency 16 with stubbed adapters. It is
  a correctness and completion-bound check, not a provider latency benchmark.
  The checked-in k6 scripts are not an authenticated RAG baseline: they use an
  obsolete `/api/rag/query` path and do not establish a workspace session.

  For any approved provider-backed comparison, record the application commit,
  environment, synthetic fixture and model versions, sample count, concurrency,
  cache conditions, failures, and rates of grounded answers and successful
  comparisons. Compare the same workload before and after each change. Report
  median and p95 only with their sample counts and describe small samples as
  exploratory, not service-level estimates. Record provider charges or tokens
  only when independently available; call counts are not a bill.

  Authenticated `/actuator/metrics` exposes query outcomes, cache hits and
  misses, provider call counts/durations/errors/rejections and indexing executor
  gauges; it is not publicly exposed. These aggregate metrics alone do not
  provide per-request cost attribution or a complete latency distribution.
  Langfuse traces and Micrometer metrics are separate: `dev_test_2` disables
  trace sampling, while preprod tracing must be checked for completeness before
  calculating stage percentiles. Infomaniak logical-operation spans carry
  provider-reported token counts when available and mark missing usage as
  unknown. The PostgreSQL provider-usage ledger also records logical operations
  independently of trace sampling. A reranking response that fails validation
  is recorded as a failed operation, retaining any reported token usage.
  The ledger does not record every physical HTTP request and is not a complete
  billing report. Because Spring AI
  synthesizes zero usage for stream chunks without usage, zero-token streaming
  results are conservatively marked unknown. Whisper billing units are unknown.
  The evaluation harness does not currently
  measure time to first streamed draft. Do not copy prompts, answers, document
  contents, identifiers or credentials into baseline reports.

  ### Infomaniak usage reports

  After an authenticated evaluation session closes, the harness prints suite and
  cumulative-run summaries and writes a JSON report to `tests/results/usage/`.
  `RAG_USAGE_REPORT_DIR` changes the output directory. Set `RAG_USAGE_RUN_ID`
  to the same UUID to group separate suite invocations; the live gate creates
  and shares one automatically. The reports contain logical operations, model,
  timestamps, status, provider-reported token counts, price snapshot and
  estimated CHF, but no prompts or answers. `httpClientInvocations` counts
  RestClient invocations for reranking and Whisper (one per submission, poll
  and download) and SDK transport invocations for chat and embeddings,
  including SDK retries. These are client invocations, not physical network
  requests, successfully transmitted requests, billable calls, or charges;
  transport-level retries and redirects are not counted. Historical records,
  unfinished operations and failed or cancelled chat streams remain unknown.
  Totals sum only known invocation counts and include
  `unknownHttpClientInvocations` so partial totals are not mistaken for complete
  counts. Unfinished indexing jobs prevent
  workspace cleanup so that their usage is not discarded. An unavailable
  report fails the evaluation; a login failure or terminated process can prevent
  a report from being produced.

  **Attribution verification:** In an earlier `dev_test_2` live retest,
  provider calls were recorded without their run or suite even though the
  browser sent correlation headers. A local integration regression now
  exercises authenticated synchronous and streamed queries plus asynchronous
  indexing against PostgreSQL, including an untagged follow-up request.
  Evaluation API calls now send the run and suite headers explicitly in addition
  to the browser fetch wrapper. The fix has not yet been verified against a real provider. Do not treat
  the old run's zero per-suite totals as evidence that no calls occurred.

  Live evaluation HTTP calls retry only requests that cannot have taken effect:
  a 429 for any method (honoring `Retry-After` up to 65 seconds) and a
  502/503/504 for `GET` (two-second wait), three attempts at most. Uploads,
  indexing and queries are not repeated after a gateway error. Failure messages
  name the path and status only, not the response body. This is a test-harness
  safeguard, not application evidence that provider failures are resolved, and
  final failures still fail the suite.

  The harness sends run and suite headers only after sign-in, and only when
  `/api/me` reports `ROLE_ADMIN`. A run with a non-administrator account passes
  or fails on its own checks but produces no usage report, and says so.

  An administrator can query `/api/admin/provider-usage` with optional `runId`,
  `suite`, `limit` and `offset` parameters. Omitting `runId` includes both test
  and uncorrelated application operations, not just test runs. Pages and totals
  are not a transactionally consistent snapshot while operations are active.
  Non-admin evaluation users are not tagged; a suite that makes provider calls
  through such a session needs additional secure correlation.

  Treat known totals as partial estimates: unknown token usage, unpriced
  models, SDK retries, interrupted requests and transcription processing may
  add charges. One transcription operation can involve multiple HTTP requests.
  Verify totals against Infomaniak billing. The seed rates in migration V23
  are CHF prices observed on 2026-12-04, not verified historical effective
  rates. To update rates, add a new uniquely identified row with the model,
  operation, currency, per-million rates, applicable date and source; never
  overwrite historical rows. Calls snapshot the rate selected when they start.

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

The agent comparison question does not specify a document order, so the
evaluation accepts either order while checking that removed and added
paragraphs match that direction. A failure reports a fixed category, not
filenames or document text. Previously recorded filename assertion failures
did not capture the response, so their cause remains unknown.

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
`hslu-live`, `preprod-smoke`, `preprod-models`, and `preprod-model-comparison`.
Review their target environment and possible
provider cost before running.

For model selection, run **only on preprod**. `preprod-models` requires one
previously protocol-verified alternative answer model and planner model in the
operator allowlists. It creates a unique synthetic reference, verifies cited
answers with the alternate models through direct and agent APIs and the
streaming GUI, checks rejection of unlisted choices, and confirms that global
defaults are unchanged. Run it twice after deployment for the test/retest gate;
retain both evaluation and provider-usage reports. This does not ingest the
downloaded real-record corpus. The wrapper accepts this suite only in the
preprod evaluation path; running inside the VM avoids external callback changes.

`preprod-model-comparison` is a separate preprod-only paired quality/cost suite.
Set `RAG_EVAL_TARGET=preprod_test` explicitly and enable exactly two answer models;
keep the default planner. Two fresh synthetic fixtures exercise English/German
facts, multi-fact answers, missing evidence, and conflicting drafts. Each query
is repeated to observe cache behavior; agent answers use the default planner.
It makes 44 bounded streaming answer requests (absolute ceiling 60), records
time to the first **draft event** and stream completion separately, and retains
the verified final result and usage snapshots in `model-comparison-<id>.json`.
First-draft latency is not raw provider token latency and can be absent on a
cache hit. Results are a small paired sample, not a p95/SLA benchmark.

The suite stops when usage/cost is unknown, calls or jobs remain unfinished, or
observed cumulative cost reaches CHF 0.05. This is a between-request stop guard,
not a provider-enforced monetary cap: the current request can cross the ceiling.
The candidate needs the new model price migration before live evaluation;
previously unpriced historical calls are deliberately not backfilled.
Valid JSON alone does not qualify a planner: require repeated workspace-only
search, exact comparison IDs, and missing-file null-field cases. Ministral
remains an answer option only in the recommended operator configuration until
those semantic checks pass.

### Latest optimization verification (2026-12-05)

Commit `4bb190e` passed 655 tests via `-Pall verify` on the preprod VM,
including PostgreSQL migration regressions and the existing coverage floors.
The candidate frontend and stream-profiler checks passed 20 Chromium tests
twice on that VM. Two bounded provider planner runs passed all three Gemma
semantic cases; Ministral did not pass the complete matrix.

The paid `preprod-model-comparison` application suite remains unexecuted.
The active preprod app is still `41fd5b5`, without V26 or execution metadata,
so it cannot verify the candidate's price/provenance behavior. Authorize a
candidate rollout before running that gate. Local `dev_test_2` now runs
`4bb190e` with V26; only deployment readiness/HTTP checks were performed there,
not test suites or paid evaluations. No hosted CI was triggered for this commit.

### Files batch workflow
The Files batch workflow is covered by preprod Chromium checks: visible-only
selection under filters, eligible screening with workspace/CSRF headers,
explicit review acknowledgement and cancellation, partial approval failure
reporting, and exclusion of unreadable screening results. The complete browser
suite passed 23 checks twice for this change. These use a stubbed backend on
the preprod VM; they do not upload documents or make paid provider calls.
The batch GUI changes have not been deployed.

## LangSmith tracing

LangSmith is optional. Set `LANGSMITH_API_KEY` and, optionally,
`LANGSMITH_PROJECT` in an ignored environment file, then use
`compose.langsmith.yaml` instead of `compose.langfuse.yaml`. The overlay enables
the Spring profile and sends OTLP traces to LangSmith. Do not combine both
tracing overlays. Default Maven tests and CI require no LangSmith credentials
and send no traces to LangSmith.
