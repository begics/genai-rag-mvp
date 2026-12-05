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
The existing unknown-cost/unfinished-job checks and CHF 0.05 between-request
guard apply. Do not interpret that guard as a hard billing cap.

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
