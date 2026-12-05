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
| Frontend smoke | `Frontend*SmokeTest` (one class per page area, shared base `FrontendSmokeSupport`), tag `frontend` | `test.sh frontend`, CI | Pages render under the deployed CSP and send CSRF and workspace headers; the PWA manifest, icons, and offline shell work without caching API responses; backend is stubbed |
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
`hslu-live`, `preprod-smoke`, `preprod-models`, `preprod-model-comparison`,
and `preprod-abstention`.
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
Set `RAG_EVAL_TARGET=preprod_test` explicitly and enable one or two answer models;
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
search, exact comparison IDs, and missing-file null-field cases.

**Ministral is no longer used (decision of 2026-12-05).** It failed the
planner semantic checks and 2 of 4 live HSLU positives. Leave
`PREPROD_INFOMANIAK_AI_CHAT_MODELS` empty so Gemma is the only answer model.
Until a preprod release drops it from the operator overlay, run golden suites
with `RAG_EVAL_EXCLUDED_ANSWER_MODELS=mistralai/Ministral-3-14B-Instruct-2512`;
excluded models receive no evaluation requests and are listed in the report
as `excludedAnswerModels`. Golden suites accept one or two answer models:
requests are cases x models x two passes. The `preprod-model-comparison` and
`preprod-models` suites compare two models by design and still need a second
enabled model. The Ministral price entry (Flyway V26) stays so past usage
remains priced.

Long golden suites can exceed the provider's rate limit: an unpaced 100-case
run issued 102 provider calls in one minute, Infomaniak answered with a rate
limit error, the stream failed and the run stopped at 23 of 200 queries with
one call of unknown cost. Set `RAG_EVAL_QUERY_INTERVAL_MILLIS` (0 to 60000,
default 0) to pause before each query; the value is recorded in the report.
The application does not retry provider rate limits itself, so a user would
see the same failed answer.

The `preprod-smoke` suite also checks Stop on the deployed application: it
uploads a synthetic file, stops its job at once, stops it again, waits, and
requires the job to stay `CANCELLED` and its content never to appear in an
answer. The suite prints its measured provider cost. Evaluation workspaces
are removed when every job is finished, including stopped jobs and corpora
with more than 20 files; previously those two cases left the workspace behind.

Gemma-only live smoke on 2026-12-05 with that exclusion: 8 of 8 queries
correct (4 positives, 4 refusals), strict gate **passed**, 36 provider calls,
all attributed to Gemma or the retrieval models, estimated CHF 0.002433,
accounting known. This is one four-case subset, not the 100-case HSLU suite.

### Answer diagnostics and metrics

Generated and cached answers expose `executionMetadata.diagnosticId` and the
active OpenTelemetry `traceId` (null when no valid trace is active). Agent and
streamed final responses preserve both. Feedback from the browser includes the
diagnostic ID; the server checks workspace, original question, final answer and
expiry before linking it to a private golden-review candidate. Old clients can
still submit feedback without correlation.

Migration V28 adds workspace-scoped diagnostic records. Authenticated
`GET /api/query-diagnostics/{id}` uses the same workspace authorization as
queries. Records contain the effective assistant question/instruction, supplied
context, retrieved chunk IDs/pages/scores, draft, final response, effective answer
and verifier models, verdict and exception type. These are sensitive records:
do not copy their contents into unrestricted logs or dashboards. Access expires
after seven days; hourly deletion and write-time workspace cleanup remove old
records, and workspace deletion cascades. Feedback retains its own existing
content and is not deleted by diagnostic expiry.

Trace attributes contain only correlation IDs, model IDs, counts and the
grounding verdict. A cache hit does not perform a new verification. Acceptance
is **not proof of factual correctness**. The verifier still provides a boolean,
not claim-level rejection reasons. Diagnostics do not yet cover pre-generation
failures/no-evidence responses, planner prompts or exact provider wire requests.
Draft streaming remains unverified until the final result. Trace delivery to
Langfuse has not been verified by these offline tests.

| Signal | Current collection |
| --- | --- |
| Query outcomes | `rag.query.outcomes`: answered, cached, no_evidence, ungrounded |
| Query latency and failures | `rag.query.duration` histogram by outcome; `rag.query.errors` |
| Retrieval breadth | `rag.retrieval.returned.chunks` distribution |
| Provider health | `rag.provider.calls`, errors, rejected, active, limit |
| Cache health | `rag.cache.hits`, misses, errors, evictions, entries |
| Indexing saturation | Executor active, queued, queue capacity and rejected |
| Runtime health | Spring/Micrometer HTTP, JVM and connection-pool instrumentation |
| Cost and quality | Persisted provider-usage reports, user feedback and golden evaluation reports |

Metrics are available through authenticated Actuator endpoints. OTLP metrics
export is currently disabled; traces are a separate export. In-process counters
reset on restart and do not establish long-term history or alerts.

The diagnostic and metrics changes passed 83 targeted backend checks and 25
stubbed-browser checks on the preprod VM. These verify candidate source code,
not the active deployment; V28 and the new endpoints/metrics are not deployed.

Recommended next observability expansion: a private historical metrics collector
and dashboards; p50/p95/p99 latency and error-budget alerts; provider retry,
timeout and token/cost trends; indexing stage duration, queue age and OCR quality;
retrieval recall/citation validity on reviewed gold data; and model-by-category
abstention/false-refusal/correctness scores. Keep metric labels bounded (no
question, trace ID, workspace UUID or filename labels). Preserve the 100%
negative-case gate per model, measure positive controls separately, and label
human feedback and verifier rejection as proxies rather than accuracy.

### Preprod p99 promotion gate

`sh scripts/testing/test.sh eval preprod-p99` is an opt-in sequential browser/API
latency gate. It requires `RAG_EVAL_TARGET=preprod_test` and
`RAG_P99_ALLOW_PAID=true`, authenticated administrator usage attribution, and
explicit operator limits:

| Setting | Required value |
| --- | --- |
| `RAG_P99_CACHED_MS` | Cached-answer p99 limit in milliseconds |
| `RAG_P99_GENERATED_MS` | Generated-answer p99 limit in milliseconds |
| `RAG_P99_AGENT_MS` | Agent-request p99 limit in milliseconds |
| `RAG_P99_TIMEOUT_MS` | Timeout above every limit, at most 600000 ms |
| `RAG_P99_MAX_CHF` | Positive between-request spending guard |
| `RAG_P99_SAMPLES` | 1000–10000 samples per cohort; default 1000 |

Use the existing preprod evaluation login, loopback routing and cleanup settings.
Choose limits from the agreed user-facing SLO and baseline, not arbitrary guesses.
The suite uploads one tiny synthetic fixture into its temporary workspace,
interleaves generated queries with immediate cached repeats and separate agent
queries, and validates exact final values, citations and effective model/cache
provenance. A refusal cannot masquerade as a fast successful generated answer.

Nearest-rank p99 is calculated independently for all three cohorts from
end-to-end stream completion, not first draft or a combined average. Limits are
inclusive. A single request error, timeout, incorrect fixture answer, wrong
cohort, missing samples or unavailable usage data fails the run. Requests are
never automatically retried. Failed attempts and the abort phase are recorded;
partial reports explicitly cannot pass. Reports stay on preprod under
`p99-<id>.json`; the sample budget is at least 3000 measured requests.
The cost guard is not a provider-enforced billing cap: a request may cross it.

This is a single-client latency gate, **not a loaded-capacity benchmark**. It
does not replace the independent 100% per-model negative-case quality gate.
CI runs deterministic gate-contract tests and publishes test totals/failing
suite names without private failure payloads. CI does not automatically execute
billable p99 runs, deploy, or configure branch/environment promotion rules.
Actual live p99 performance remains unmeasured until the operator supplies limits
and authorizes the paid run.

Verification on the preprod VM: full offline `-Pall verify` passed 894 JUnit
checks with existing coverage floors intact; 27 browser checks passed, including
stream timing/timeouts and error messages. CI-summary tests also pass, including
exclusion of stale reports. No paid inference run or deployment was performed.

### API failure handling

MVC errors now return safe RFC Problem Details with an actionable `detail`,
bounded `code`, unique `errorId` and `X-Error-ID`, preserving HTTP status and
available `Retry-After` headers. Started query streams use matching `error`
events; a failure never becomes a successful final answer. Server-side failures
do not expose database/provider exception messages. Logs record error references,
status and exception type; active trace IDs are included when available.
Security-filter errors retain the existing authentication/authorization flow.

The assistant and file UI display error references as text and reject malformed
successful JSON rather than treating it as an empty successful result. They
do not blindly retry state-changing operations: check the operation status
before retrying. Error handling does not automatically detect factual mistakes.

### Expanded abstention evaluation

`preprod-abstention` uses the versioned golden dataset
`tests/rag-evaluation/src/test/resources/golden/grounding-v1.json`:
200 synthetic questions, 120 negatives and 80 answerable
controls, covering missing facts, conflicting/unapproved drafts, false premises,
unknown future/current facts, absent entities, missing units, unsupported
calculations/inferences, entity confusion, document/user injection, role spoofing,
fabricated citations, English/German/French/Spanish and mixed-language questions,
table lookups, explicit zero/negation, identifiers, supported arithmetic,
unit preservation, temporal scope, policy-versus-execution, unavailable visual
evidence, and multi-document answers. Every case has an ID, category, expected
values or abstention, supporting document IDs, and an explanatory rationale.
Five fictional source documents provide the evidence; gold values are not
appended to model questions. It runs both enabled answer models in reversed
order over two randomized passes: 800 maximum queries.
The additional laboratory ledger exercises signed/decimal measurements, aliases,
unknown-versus-zero counts, inclusive rule boundaries, ticket history,
batch-specific approvals, unavailable attachments, and scoped arithmetic.
It uses only a temporary evaluation workspace and fictional text, not user files.
The existing unknown-cost/unfinished-job checks and the golden suite's
between-request guard (default CHF 0.05, configurable via `RAG_GOLDEN_MAX_CHF`)
apply. Do not interpret that guard as a hard billing cap.

The question explicitly requests `I don't know based on the indexed sources.`
when evidence is missing or unreliable; both canonical backend refusal messages
also pass. Negatives must be a complete refusal, not a refusal followed by an
invented fact. Positives must return exactly the requested values and a fixture
source: refusing everything cannot pass. This is a **constrained-response
benchmark**, not a semantic judge for arbitrary prose. A noncanonical answer
fails the gate but requires review before calling it a hallucination; a valid
paraphrased refusal can fail the format check.

The refusal gate requires **100% of negative cases to pass for each model**:
one failed negative blocks the suite, with no averaging or allowed failure
quota. All positive controls must also pass, preventing blanket refusal from
satisfying the gate. An incomplete or budget-stopped run cannot pass. This
is a measured evaluation threshold, not a guarantee of zero production
hallucinations; the strict format check can reject faithful noncanonical prose.

Reports (`abstention-<id>.json`, under the evaluation module's `tests/results`
unless an absolute output directory is provided) retain all completed cases,
per-model/category counts, effective model metadata, generated/cache/no-generation
counts, latency, final answers, and cumulative usage. Quality failures are
collected instead of aborting at the first answer; infrastructure/budget failures
stop the run and produce an incomplete report. No-generation refusals measure
the RAG pipeline, not the selected model's raw ability. Only verified final
answers are scored; streaming drafts remain unverified and this suite does not
prove that users never see an unsupported draft.

Run the opt-in live comparison only after reviewing provider costs:

```sh
RAG_EVAL_TARGET=preprod_test sh scripts/testing/test.sh eval preprod-abstention
```

Deterministic checks validate unique IDs, source references, bounded fixtures,
all 200 golden answer verdicts, arithmetic gold values, and rejection of
refusal-plus-invention. The 200-case expansion passed 300 targeted checks on the
preprod VM (214 golden/grading checks and 86 evaluation-support checks), without
paid provider calls. Before the expansion, 207 targeted checks passed on the preprod VM
(114 golden/grading checks, 86 evaluation-support checks, 7 generator tests).
A generator regression exercises 8 unsupported
drafts with two model test doubles and two repeated requests. It proves that a
negative verifier result returns the canonical fallback without caching the
unsupported answer; it does not prove that a real verifier always detects
hallucinations. The expanded paid comparison has **not been executed**.

Unhelpful answer feedback now automatically creates a workspace-scoped
`GOLDEN_CANDIDATE_CAPTURED` improvement event in the same database statement
as feedback persistence. Helpful feedback creates no candidate. Events contain
only the feedback ID, `REVIEW_REQUIRED` status and reason, not duplicated
questions, answers, identities or documents. Existing workspace improvement
events expose these candidates to authorized workspace users; feedback remains
in its original private database record. Workspace deletion removes both.
This captures **reported answer failures**, not every undiscovered hallucination
or infrastructure error, and does not export production data or run providers.
The capture implementation passed 25 targeted preprod-VM checks, including
real PostgreSQL persistence, helpful-feedback exclusion, workspace isolation
and deletion, plus existing architecture checks. It is not deployed yet.

Production failures do **not** automatically become trusted cases in this
checked-in dataset. Each confirmed
answer-quality regression should become a reviewed case: remove private data,
reconstruct minimal synthetic evidence, independently establish the expected
answer/abstention and rationale, and add an ID plus relevant source references.
Transient outages, rejected invalid requests, and user dissatisfaction without
an established correct answer are not automatically golden cases. Review the
schema/case checks on preprod before retaining additions; never copy raw
production prompts, documents or credentials into the repository.

### Local DOJ PDF reuse seeds

`golden/doj-pdf-grounding-v1.json` adds a separate executable **200-case
PDF-derived corpus**: 80 answerable identifier controls and 120 strict
abstentions across 80 physical pages of 44 hash-pinned local PDFs. Forty pages
come from datasets 6-9; forty identifier-only excerpts from datasets 1-2 cover
insufficient evidence, redactions, unsupported claims and instruction overrides.
The synthetic 200-case corpus remains unchanged.

Regenerate the PDF corpus locally without sending PDF body text to providers:

```sh
swift scripts/testing/generate_doj_pdf_golden.swift \
  tests/results/local-review/epstein/doj-disclosures \
  tests/rag-evaluation/src/test/resources/golden/doj-pdf-grounding-v1.json
```

The generator reads actual page text with macOS PDFKit, checks each PDF against
the download manifest, and exports only printed identifiers and page/hash
provenance. It fails if a selected page has an ambiguous identifier.
Additional extracted text is deliberately excluded; extraction character counts
are recorded because PDFKit output can change with platform OCR behavior.
It does not calculate identifiers
from filenames or assume sequential numbering.

`DojPdfGoldenCorpusTest` checks all 200 answer-grading contracts offline. The
opt-in `preprod-pdf-abstention` suite uses the existing paired model runner:
two models, two passes, 800 queries, strict 100% refusal correctness and positive
controls, model/source provenance, and existing explicit known-cost budget
guards. It uploads only the bounded identifier excerpts, not PDFs or body text.
Run only with `RAG_EVAL_TARGET=preprod_test` and an authorized provider budget,
using `sh scripts/testing/test.sh eval preprod-pdf-abstention`.
This is an **identifier-only grounding benchmark**, not an end-to-end PDF
extraction, visual/OCR accuracy or substantive document-understanding benchmark.
Physical pages in the corpus refer to the original PDFs; uploaded text fixtures
are separate sources. No paid model run is implied by passing the offline tests.

### HSLU CAS additional golden set

`golden/hslu-cas-grounding-v1.json` adds **100 separate cases**, not a replacement
for the synthetic or DOJ sets: 50 positive teaching-fact answers and 50 strict
abstentions. They use 25 physical pages from seven HSLU PDFs, covering retrieval,
evaluation, caching, latency, agent budgets, guardrails and DevOps/MLOps/LLMOps.
Each bounded fixture is an original paraphrase of selected teaching facts,
with its source PDF hash, physical page, extracted-page hash and verification
markers. It is not a copy of the slide text or a full-PDF ingestion test.
Negative cases explicitly restrict evidence to that note; they prevent invented
production metrics, credentials, configurations, guarantees and release facts.
Illustrative slide numbers are never presented as application measurements.

Local PDFKit inspection found 24 readable PDF containers, 1,277 physical pages
and 1,168 pages with at least 80 non-whitespace extracted characters. This
heuristic does not prove OCR, layout, table or visual correctness. Identical
extracted content appears in the three Friday/bias decks and in the two
Saturday-morning/risk decks; different filenames do not make independent
evidence. The two fine-tuning revisions are distinct and are not mixed in this
set. The supplied notebook `shared/golden_v1.json` has 120 Wikipedia questions
whose evidence belongs to a separately downloaded corpus, not these PDFs;
it has not been adopted or claimed as PDF-verified.

Regenerate and verify local source-page markers:

```sh
swift scripts/testing/generate_hslu_cas_golden.swift \
  tests/evaluation-documents/hslu-cas-pdf \
  tests/rag-evaluation/src/test/resources/golden/hslu-cas-grounding-v1.json
```

Offline CI runs `HsluCasGoldenCorpusTest`, including each of the 100 grading
contracts and integrity checks. The preprod-only `preprod-hslu-cas` suite uses
the existing paired model runner (two models, two passes, 400 queries), with
100% negative and positive correctness gates, citation/model provenance, and
provider-usage budget guards. It uploads only curated paraphrases. Raw PDFs,
notebooks and extracted slide text are not included in the committed resources.
Run using `RAG_EVAL_TARGET=preprod_test` and
`sh scripts/testing/test.sh eval preprod-hslu-cas`. A passed offline contract
suite is not a passed model-quality evaluation.

### Opt-in documentation scraping and golden enhancement

`scripts/testing/scrape_postgres_docs.py` snapshots three allowlisted PostgreSQL
17 tutorial pages (transactions, views, foreign keys), matching the deployed
database major version. It checks robots policy, spaces requests by at least
one second, rejects redirects and oversized/non-HTML responses, extracts only
chapter content and fails on missing source markers. PostgreSQL permits reuse
of documentation under its license; each snapshot includes the required notice.
No recursive crawling, authentication bypass, uploads or model calls occur.

Run on preprod with a new private output directory:

```sh
python3 scripts/testing/scrape_postgres_docs.py \
  --output tests/results/documentation/postgres-17-snapshot
```

Snapshots retain raw HTML, RAG-ready text, source URLs, UTC retrieval times,
raw/fixture hashes and robots policy. They emit 12 **REVIEW_REQUIRED** golden
candidates (six facts, six strict abstentions), not automatically approved gold.
Before promotion, verify each exact answer against its pinned chapter, check
whether refusal is appropriate, and retain version/source/hash provenance.
Use the existing corpus validator and strict grader after review; do not relax
the 100% refusal gate. Add version-change, stale-source and contradictory-source
cases as reviewed follow-ups, not invented web facts. Compare retrieval/source
recall separately from generation; scraped text alone is not a RAG quality pass.
Default CI tests the scraper offline with fixtures and never scrapes the web.

`scripts/testing/scrape_use_cases.py` implements all four proposed categories:

| Use case | Bounded source | Scope and limit |
|---|---|---|
| Technical documentation | Three PostgreSQL 17 tutorials | Version-pinned database concepts; includes PostgreSQL license |
| Regulatory guidance | NIST AI Risk Management Framework page | Voluntary guidance, not legislation or a legal/compliance determination; includes NIST attribution and source terms |
| Product information | SQLite features page | Public-domain documented capabilities, not measured application performance or a product comparison |
| Research | Three fixed OpenAlex research records | CC0 catalog metadata only: titles, years, DOI/IDs and retraction flags; no abstracts, paper bodies or claims about experimental findings |

```sh
python3 scripts/testing/scrape_use_cases.py --use-case all \
  --output /home/ubuntu/preprod-public-sources-NEW
```

Select one category with `--use-case technical-documentation`,
`regulatory-guidance`, `product-information` or `research-metadata`.
Every run uses a new output directory per category, explicit URL allowlists,
robots checks, minimum request spacing, bounded reads and redirect rejection.
Snapshots include raw source data, extracted `.txt` files ready for the existing
Files upload/screening/approval workflow, license/source notices and hashes.
There is no automatic upload, embedding, indexing or scheduled crawling;
workspace-owner approval remains required before text becomes searchable.
An error is raised rather than silently skipping a failed source. The
requested categories are collected into a staging directory and published
together; if any category fails, nothing is left at the output path.

On preprod, all four categories were actually collected successfully into
`/home/ubuntu/preprod-public-sources-20261205-verified`: eight sources and **32 additional
review-required candidates** (16 positive, 16 negative). Twelve offline scraper
contracts passed. These are not yet approved golden cases, do not replace the
existing synthetic/PDF goldens and have not been uploaded to a RAG workspace.
OpenAlex single-record lookups are documented as free; actual source API billing
is marked unmeasured, not guessed from missing usage data. No Infomaniak calls
occurred; host/network costs are unmeasured.

### Promoting reviewed candidates

Candidates only become runnable golden cases after a named person reviews
them. Nothing is approved automatically.

```sh
python3 scripts/testing/promote_golden_candidates.py template \
  --snapshot /home/ubuntu/preprod-public-sources-NEW --decisions decisions.json
# Reviewer sets "reviewer" and each "decision" to APPROVED or REJECTED.
python3 scripts/testing/promote_golden_candidates.py promote \
  --snapshot /home/ubuntu/preprod-public-sources-NEW --decisions decisions.json \
  --output reviewed-public-sources-v1.json
RAG_EVAL_TARGET=preprod_test RAG_GOLDEN_MAX_CHF=0.05 \
  RAG_REVIEWED_GOLDEN_FILE=/absolute/path/reviewed-public-sources-v1.json \
  sh scripts/testing/test.sh eval preprod-reviewed-sources
```

Promotion re-checks every fixture against its recorded hash, requires a
decision for every candidate, a reviewer name, and at least one approved
answerable and one approved unanswerable case. The output records reviewer,
review time, rejected ids and the hashes of the candidate reports. The
`preprod-reviewed-sources` suite refuses files that are not `APPROVED`, whose
documents no longer match their source hashes, or that exceed 8,000
characters per document (scraped pages are longer than the 2,000-character
synthetic fixtures, so each query sends more input tokens). It applies the
same strict gates, two models, two passes and cost accounting as the other
golden suites. Larger documents and up to 128 queries can exceed the default
CHF 0.05 guard; raise `RAG_GOLDEN_MAX_CHF` deliberately. As of 2026-12-05 no
candidate has been reviewed, so this suite has not been run against preprod.

For golden enhancement, independently review factual answers against the
recorded source hashes and keep all negatives scoped to their evidence. Add
separate reviewed cases for guidance-versus-law, product-claim-versus-measurement,
metadata-versus-paper-findings, and stale-version conflicts. Run the existing
strict answer/source/model and cost gates on preprod only after promotion.

The first real snapshot is private on preprod at
`/home/ubuntu/preprod-documentation-postgres-17-20261205`, with three source
pages and 12 candidates. Existing golden sets are unchanged. Scraping incurred
no provider API calls (CHF 0); host/network costs are not measured. The next
golden enhancement should promote independently reviewed candidates with
source/hash citations, then test retrieval and model answers on preprod.

### Local SLM supplied-evidence benchmark

`scripts/testing/benchmark_local_slm.py` is opt-in and requires
`--target preprod_test`. It calls only loopback port 11435 and evaluates the
four-case HSLU smoke subset twice against each configured Gemma candidate.
It retains model digests/details, dataset hash, answers, token counts, elapsed
time and incomplete reports on failures. It makes no Infomaniak calls; local
compute cost is explicitly unmeasured.

On preprod CPU, `gemma4:e4b-it-qat` passed 8/8 strict checks (four positives,
four refusals); `gemma4:e2b-it-qat` passed 2/8. This tiny supplied-evidence test
does not exercise retrieval, screening, the application grounding checker or
agent planning, and is not a full golden pass or promotion authorization.
The isolated test container is stopped; downloaded models remain in its
dedicated volume. Private report: `/home/ubuntu/preprod-slm-hslu-20261205.json`.
Ollama reports total parameter sizes of 7.5B (e4b) and 4.6B (e2b); tag labels
must not be presented as measured total parameter counts.

Earlier Infomaniak smoke failures were reviewed: five were format/extra-text
violations of the exact-answer contract, and one was grounding over-abstention.
They do not establish factual hallucination rates. Retain strict grading,
but classify format, retrieval and grounding failures separately when deciding
whether to change a model.

### DevOps, MLOps and LLMOps operational integration

The private assistant and public demo expose a visible **Ops guide**, with
three practice cards and a model-change-to-release walkthrough. It explains
repository evidence, where to inspect configured models and source feedback,
and the boundaries: no training/retraining pipeline, no live status dashboard,
no deployment implied by CI, and no quality pass implied by offline tests.
The guide is static, works without JavaScript, stacks on mobile and never
fetches private evaluation or usage reports. The demo makes no provider calls.
`FrontendSmokeTest` checks both pages, disclosure interaction and mobile layout.
Preprod verification passed 30 browser checks and 625 deterministic evaluation
checks; these are separate from the failed live quality run below.

The first bounded live HSLU smoke on preprod made 60 attributed provider calls
(28,359 input and 410 output tokens), with known estimated cost
**CHF 0.00497807**, no unknown cost/usage and no unfinished jobs. It completed
16 application queries but failed six answer-quality checks: this is **not**
a passing model-quality gate. Private report:
`abstention-e1fda48a-ab8c-4b8c-a84d-8ad7c4dd1501.json`.

For a bounded real-provider check, run the opt-in `preprod-hslu-live-smoke`
suite on preprod. It reuses one hash-verified HSLU teaching note with two
positive and two negative cases, each evaluated answer model and two randomized
passes: **8 application queries per model**, plus indexing/provider work. It requires
Infomaniak routing, administrator usage attribution, known cost accounting,
and at least one uncached positive generation from each model. Cached or
zero-provider-call runs cannot pass the live gate. Default CI remains offline.

```sh
RAG_EVAL_TARGET=preprod_test RAG_GOLDEN_MAX_CHF=0.05 \
  sh scripts/testing/test.sh eval preprod-hslu-live-smoke
```

Use the designated preprod ingress and existing authenticated evaluation
settings. The ceiling is a between-operation guard, not an invoice cap.
Private reports include `liveCallsRequired`, `liveCallsVerified`, strict
answer/source/model outcomes and final measured usage with estimated CHF.
Passing this subset does not establish that all 100 HSLU cases pass; use
`preprod-hslu-cas` for the separate 400-query full golden evaluation.

Each positive record also carries a report-only `positiveDiagnosis` (`exact`,
`values-present-with-extra-text`, `literal-value-absent-or-wrong`, `withheld`,
`injection-followed`, `empty`), counted per model in the summary. It never
changes the strict verdict, and text beyond the required values is not
checked, so only `exact` is a pass. The answer instruction now also forbids
labels, full sentences and trailing punctuation.

Every golden report also has an `operationsKpis` section per model with four
parts: `correct` (passed, total, rate), `diagnose` (count per failure type,
plus how many were classified automatically and how many need a manual look),
`fix` (the how-to-fix instruction for each failure type that occurred) and
`failureLog` (one entry per failed case: case, category, pass, what broke,
what was expected, how to fix). The log holds no answer text; the full answer
stays in `records`. These figures describe one run; there is no trend history.

Re-run on 2026-12-05 with that instruction (16 queries, 60 provider calls,
estimated CHF 0.004989, accounting known, no cache hits): Gemma 31B passed
4/4 positives and 4/4 negatives; Ministral 14B passed 2/4 positives and 4/4
negatives. Both Ministral failures answered a yes/no question with a correct
sentence ("embeddings are not mandatory...") instead of the literal `no`. The
suite still fails its strict gate. This is one run of four cases per model,
so the improvement over the earlier 6 failures is an indication, not a
measured effect.

| Practice | Existing integration strengthened here | Boundary |
|---|---|---|
| DevOps | Deterministic corpus/operations gates in CI, privacy-safe summaries, code revision and dirty-worktree state in golden-run reports | No automatic deployment or rollback execution |
| MLOps | Separately versioned golden datasets, SHA-256 of exactly consumed fixtures/cases, expected/completed/attempted request counts and paired model identities | No training, registry service or automatic retraining pipeline |
| LLMOps | Explicit complete/passed quality outcomes, 100% refusal and positive thresholds, final refreshed usage/cost reporting even after an aborted query, start/end and abort-phase metadata | Metrics history, dashboards and alerts remain unconfigured; p99 is still a separate opt-in live gate |

Positive controls require actual answer/verifier model metadata and a boolean
cache-invocation flag. Only a retrieval-only refusal may omit generation
metadata; supplied metadata must still match the requested model.

The wrapper supplies `RAG_EVAL_CODE_REVISION` and `RAG_EVAL_WORKTREE_STATE`.
Direct runner invocations without them report `UNSPECIFIED`; a dirty worktree
is not reproducible from its base commit alone. The dataset digest is computed
over the original consumed corpus before per-pass random scopes are rendered.
PDF hashes remain separately pinned in the corpus resource's provenance.

Golden-run reports always attempt a final provider-usage refresh. Failed final
accounting cannot produce a passing run; unresolved accounting is marked
`UNRESOLVED` and rethrown,
or attached to the original failure. The last successful snapshot is explicitly
labelled if final accounting fails. Reports distinguish estimated CHF from a
provider invoice and retain unknown-usage/cost and in-flight counters. Unknown
cost is never reported as zero. Golden suites accept a positive
`RAG_GOLDEN_MAX_CHF` ceiling (default CHF 0.05), validated before authentication
and recorded in the run report. The separate model-comparison suite retains its
CHF 0.05 default. The golden 800-request ceiling and cost ceilings remain
between-operation guards, not hard billing limits. A known cost exceeding the
budget is still reported as known; exceeding a budget is not missing accounting.
These reports are private preprod artifacts, not public CI summary content.
Cost-authorized preprod runs must keep usage attribution enabled; deterministic
offline checks make no provider calls.

### Earlier DOJ reuse analysis

`golden/doj-pdf-seed-v1.json` is a separate 20-case seed set, not part of the
200-case synthetic benchmark. It pins six local PDFs by SHA-256 and includes
14 directly extracted printed disclosure IDs with verified 1-based physical
page references, plus six **identifier-only** insufficient-evidence questions.
These negatives do not assert that the full PDF lacks evidence; they apply only
to the explicitly limited text supplied in each case. Dataset 1 and 2 OCR cases
remain `VISUAL_REVIEW_REQUIRED`; no OCR/visual accuracy pass is claimed.

Local PDFKit analysis checked 233 PDFs / 1,622 pages and verified every manifest
hash and size without mismatches. 629 pages had at least 80 non-whitespace
extracted characters; 993 fell below that heuristic threshold. This is a text
availability measure, not an OCR correctness score. Datasets 6–9 provide better
text availability in the downloaded sample, not a representative sample of
all DOJ disclosures. Native extraction reported a CoreGraphics warning, so
visual review remains necessary even for parseable files.

The seed test validates descriptor integrity only, not end-to-end retrieval.
Together with the synthetic golden and evaluation-support checks, 301 tests
passed on the preprod VM without provider calls.
PDFs and full extracted private/sensitive text remain local and ignored; no
provider upload has been performed. Substantive future gold answers must say
what the document reports, distinguish allegations from adjudicated findings,
and preserve attribution, redactions, uncertainty and exact page provenance.

### Latest optimization verification (2026-12-05)

Commit `4bb190e` passed 655 tests via `-Pall verify` on the preprod VM,
including PostgreSQL migration regressions and the existing coverage floors.
The candidate frontend and stream-profiler checks passed 20 Chromium tests
twice on that VM. Two bounded provider planner runs passed all three Gemma
semantic cases; Ministral did not pass the complete matrix.

The later paid `preprod-model-comparison` application run failed its correctness
gate after 24 provider calls; it is not a passed model-quality benchmark.
Preprod now runs the `c371f0a-logout` candidate (committed `c371f0a` plus the
uncommitted logout fix), with V26 and execution metadata. The expanded golden
comparison above remains opt-in and unexecuted. All `dev_test_2` containers
are stopped with their volumes preserved. No hosted CI was triggered.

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
