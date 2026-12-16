# Test plan: JUnit RAG evaluations and environment gates

The test runner is Maven/JUnit 5. The default `./mvnw -B test` run stays
deterministic and excludes live application evaluations. The only maintained
deployed test target is the local `dev_test_2` Compose stack; the `dev_test`
offline overlay and `preprod_test` overlay/runners have been removed. Historical
suite designs below are not executable unless they are listed by
`scripts/testing/test.sh eval --list`.
Historical results are in [test-results-history.md](test-results-history.md);
current deployment status is recorded in [HANDOFF.md](../HANDOFF.md).

`sh scripts/testing/environment-test.sh dev_test_2` verifies an already-running
deployment: Keycloak browser login, role access, shared session across the two
frontend ports, and cross-port logout. It does not deploy, rebuild, tear down,
or invoke a model provider. Use `scripts/local-development/deploy-dev-test-2.sh`
to deploy separately; `scripts/testing/live-gate.sh` runs selected evaluation
suites against the already-running stack and does not
deploy or tear it down. It refuses to run unless
`RAG_CONFIRM_PAID_EVALUATION=YES` is set explicitly when the selected suites
can invoke inference. Suite IDs, provider contracts, and cost categories are
maintained together in `evaluation-suites.txt`: model-capable suites are
`PAID`, while login-only suites are `NO_INFERENCE`. Listing and dry-run validate
the exact catalog entry without requiring consent or contacting the deployment.
The shell runner and direct JUnit dispatch both refuse paid suites before
opening an evaluation session unless the confirmation variable is exactly
`YES`.

The active suite IDs, dispatch handlers, provider contracts, and cost categories are maintained
in `tests/rag-evaluation/src/test/resources/evaluation-suites.txt`; both
`scripts/testing/test.sh eval --list` and the JUnit dispatcher read that file.
The previous preprod suite IDs are retired, not executable. `AbstentionEvaluation`
and `PromptComparisonEvaluation` remain reusable logic with unit coverage, while
`ModelComparisonEvaluation` remains a shared budget/fixture helper. The old
`P99Evaluation` and `PreprodSmokeEvaluation` runners are retained as historical
code, not supported CLI suites; no runner or corpus was deleted as part of the
catalog cleanup.

## Test layers

| Layer | Where | Runs in | Proves |
| --- | --- | --- | --- |
| Unit and MVC | `*Test` classes in `rag-services/*/src/test` (surefire; no Docker, no environment variables) | `./mvnw test`, CI | Behavior of one class or controller with stubbed collaborators |
| Architecture | `ArchitectureTest` | `./mvnw test`, CI | Package boundaries and the `preparation` → `retrieval` → `generation` direction |
| Database integration | `*IT` classes (failsafe), one shared pgvector container from `SharedPostgres`, one database per test class, real Flyway migrations | `./mvnw verify`, CI | SQL, constraints, workspace scoping and SQL-injection resistance (`SqlInjectionIT`) against PostgreSQL/pgvector |
| Application context | `AbstractApplicationIT` subclasses share one Spring context and the `test` profile; `RagPipelineContextIT` has its own | `./mvnw verify`, CI | Startup wiring, metrics, migrated schema (`SchemaDriftIT`), and the wired application taking a document from ingest through approval to a cited answer with offline models |
| Retrieval quality | `RetrievalEvaluationDatasetIT` with `retrieval-evaluation.json` | `./mvnw verify`, CI | Recall@5 and MRR floors on a five-case deterministic corpus |
| Dependency outages | `RedisOutageIT` (stops a real Redis mid-test), `DatabaseUnavailableTest`, `DocumentUploadServiceTest` | `./mvnw verify`, CI | Losing Redis costs only cache hits; a lost database is reported as an error, not as "not found"; a failed S3 write registers nothing |
| Coverage gate | JaCoCo in `verify`, unit and integration data merged | `./mvnw verify`, CI | Every Java application/support module emits its own report; `rag-service` line and branch coverage stays above the single floor in the root `pom.xml` |
| Gateway CSRF integration | `SecurityConfigurationIntegrationTest` | `test.sh` security-service module | Workflow POSTs (workspace, upload, indexing) pass with the token from `/security/csrf` and get 403 with a stale or missing token |
| Live browser workflow | `BrowserEvaluation` via `test.sh eval browser-live` | manual, against a running stack | Sign in, workspace, upload, index, ask through the real gateway; fails on any `/api/**` 4xx/5xx (method, path, status only) |
| GitHub organisation admission | `GithubOrganizationAdmissionTest`, `GithubOrganizationRecheckFilterTest` | `test.sh` security-service module | GitHub logins are admitted only for active org members (fail closed), and removed members lose their session on the periodic re-check |
| Frontend smoke | `Frontend*SmokeTest` (one class per page area, shared base `FrontendSmokeSupport`), tag `frontend` | `test.sh frontend`, CI | Pages render under the deployed CSP and send CSRF and workspace headers, and refresh a rotated CSRF token once on 403; the redesigned Files page shows live virus-scan and Docling progress and the review step explains why approval is needed and the Assistant explains the three-phase RAG workflow; the PWA manifest, icons, and offline shell work without caching API responses; Chromium V8 precise coverage is written to `tests/rag-evaluation/target/frontend-js-coverage.txt`; backend is stubbed |
| Frontend image permissions | `scripts/testing/test-frontend-image-permissions.sh` | local Docker, CI image job | An unprivileged Nginx can read its configuration and serve authenticated shell assets with a stub backend even when the source archive uses restrictive file modes |
| Load regression | `RagServiceLoadTest`, tag `load` | `test.sh load`, separate CI job | Concurrent queries with stubbed adapters |
| Authenticated evaluations | `RagEvaluationTest` (suite dispatcher; suites in `GroundedAnswerEvaluation`, `AccountEvaluation`, and `BrowserEvaluation`), tag `external-evaluation` | `test.sh eval <suite>`, manual | Infomaniak-backed quality, browser login and RAGAS on `dev_test_2` |

CI checks Nginx authentication routing with a stub backend, but does not check
the full live Traefik deployment, live OIDC login, or answer quality with real
models. Those remain Tier 1–3 checks.

### Authentication boundary

Application HTML requires authentication; static assets and fallback notices
are public. `rag-service` owns OIDC sessions, API authentication, CSRF and
workspace authorization. For a deployed-stack check, verify that a signed-out
browser is redirected to sign-in when requesting the assistant, that signed-out
requests to `/api/me` and `/api/workspaces` receive
`401`, and that authenticated users cannot access another user's workspace.
Run `sh scripts/testing/test.sh eval test-users` for the authenticated account,
role and workspace-isolation checks; it makes no model calls. This suite does
not replace testing the signed-out API responses and live browser OIDC flow.
The `environment-test.sh dev_test_2` browser check compares the nonblank
`/api/me` subject across the distinct legacy and parallel frontend origins,
then checks workspace access, role restrictions and cross-port logout; matching
roles alone are not proof of account continuity. It is an isolated, no-provider
acceptance check against an already-running stack and test accounts, separate
from paid evaluation and deployment.

CI configures Maven Resolver to retry transient repository downloads up to
three times, with each retry wait capped at 30 seconds. If artifact resolution
still fails with HTTP 429, the step is rerun up to twice after 30 and 60 seconds
by `scripts/testing/retry-on-rate-limit.sh`. Every step that downloads from
Maven Central uses it: the Maven verify, the load regression, the Playwright
install, the frontend smoke test, and the Docker image builds (whose Java
images run the Maven wrapper). Other failures are not retried. This does not
change checksum policy.

The first attempt always resolves from Maven Central, so a release published
minutes ago is never missing. The reruns switch to a mirror of Maven Central
(Google's `maven-central.storage-download.googleapis.com`), which does not
rate limit CI runners: the script sets `MAVEN_ARGS="-s .mvn/mirror-settings.xml"`
for the dependencies and `MVNW_REPOURL` for the Maven distribution. Docker builds
receive both as build arguments (`MAVEN_ARGS`, `MVNW_REPOURL`, empty by default).
The mirror settings are appended to any existing `MAVEN_ARGS` (GitHub's runners preset
`-ntp`). A caller's own `-s` settings file or `MVNW_REPOURL` is left alone, and
`MAVEN_MIRROR_URL` overrides the mirror address.

## Tiers

### Tier 0: baseline local checks

- Run `./mvnw -B verify` (needs Docker, nothing else). It is the same command
  CI runs: unit tests, then the Testcontainers integration tests, then the
  JaCoCo floor (91 % lines / 74.5 % branches for `rag-service`) on the merged
  coverage of both. A missing Docker daemon fails the build; integration tests
  are never skipped. The HTML report is under
  `rag-services/rag-service/target/site/jacoco/`. For a fast loop without
  Docker use `./mvnw -B test`.
- Run `sh scripts/testing/test.sh load` for the load regression. It uses
  stubbed adapters and makes no network or paid AI calls.
- Run `sh scripts/testing/test.sh frontend` for the browser smoke test of the
  Assistant, Files, and Operations pages. It serves the static files with the Nginx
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
- Validate the base and `dev_test_2` Compose configurations with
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
  Langfuse traces and Micrometer metrics are separate. The local `dev_test_2`
  stack disables trace sampling; check completeness before calculating stage
  percentiles in any environment where tracing is enabled. Infomaniak logical-operation spans carry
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

  Attribution regressions exercise authenticated synchronous and streamed
  queries plus asynchronous indexing, including an untagged follow-up request.
  Evaluation API calls send correlation headers explicitly in addition to the
  browser fetch wrapper. Do not treat missing attribution as zero usage.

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

### Tier 1: deterministic local checks

Run the Maven unit, integration, load, and frontend profiles described in Tier 0.
These tests use stubs or disposable Testcontainers and do not require an external
application deployment or make paid model calls.

### Tier 2: authenticated live evaluations (paid opt-in)

The only maintained deployed target is the local `dev_test_2` Compose stack.
Start it with `sh scripts/local-development/deploy-dev-test-2.sh`, then choose
available suites with `sh scripts/testing/test.sh eval --list`. The live gate
runs the configured authenticated suite set through
`sh scripts/testing/live-gate.sh`; browser, extraction, RAG, and agent checks
can incur Infomaniak charges. These tests clean up their temporary workspace
and upload records, but remain quality checks rather than deployment health
oracles. The optional `sh scripts/testing/environment-test.sh dev_test_2`
wrapper also tears down the stack when it finishes.

There is no maintained offline `dev_test` overlay or remote `preprod_test`
runner. Do not use historical commands or suites for those targets. For local
RAGAS scoring, run `sh scripts/testing/run-infomaniak-hslu-ragas.sh` against the
selected Infomaniak environment; this makes paid calls for both answer
generation and judging. The persistent `ragas-service` provides the same
Infomaniak-backed evaluator to the Operations UI through authenticated private
proxy endpoints.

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

Recommended next observability expansion: a private historical metrics collector
and dashboards; p50/p95/p99 latency and error-budget alerts; provider retry,
timeout and token/cost trends; indexing stage duration, queue age and OCR quality;
retrieval recall/citation validity on reviewed gold data; and model-by-category
abstention/false-refusal/correctness scores. Keep metric labels bounded (no
question, trace ID, workspace UUID or filename labels). Preserve the 100%
negative-case gate per model, measure positive controls separately, and label
human feedback and verifier rejection as proxies rather than accuracy.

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

### Offline abstention corpus

The retired live evaluation used the versioned golden dataset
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
appended to model questions. It runs one or two enabled answer models over
two randomized passes, reversing model order when two are enabled: 800
maximum queries.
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

No live abstention suite is currently registered. The following corpus and
regression descriptions document offline validation only.

Deterministic checks validate unique IDs, source references, bounded fixtures,
all 200 golden answer verdicts, arithmetic gold values, and rejection of
refusal-plus-invention. A generator regression exercises 8 unsupported
drafts with two model test doubles and two repeated requests. It proves that a
negative verifier result returns the canonical fallback without caching the
unsupported answer; it does not prove that a real verifier always detects
hallucinations.

Unhelpful answer feedback now automatically creates a workspace-scoped
`GOLDEN_CANDIDATE_CAPTURED` improvement event in the same database statement
as feedback persistence. Helpful feedback creates no candidate. Events contain
only the feedback ID, `REVIEW_REQUIRED` status and reason, not duplicated
questions, answers, identities or documents. Existing workspace improvement
events expose these candidates to authorized workspace users; feedback remains
in its original private database record. Workspace deletion removes both.
This captures **reported answer failures**, not every undiscovered hallucination
or infrastructure error, and does not export production data or run providers.

Production failures do **not** automatically become trusted cases in this
checked-in dataset. Each confirmed
answer-quality regression should become a reviewed case: remove private data,
reconstruct minimal synthetic evidence, independently establish the expected
answer/abstention and rationale, and add an ID plus relevant source references.
Transient outages, rejected invalid requests, and user dissatisfaction without
an established correct answer are not automatically golden cases. Review the
schema/case checks locally before retaining additions; never copy raw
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

`DojPdfGoldenCorpusTest` checks all 200 answer-grading contracts offline. No
provider-backed PDF evaluation is registered. This is an **identifier-only
grounding benchmark**, not an end-to-end PDF extraction, visual/OCR accuracy
or substantive document-understanding benchmark.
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
contracts and integrity checks. These checks validate the corpus contract only;
there is no registered provider-backed HSLU evaluation suite.

### Opt-in documentation scraping and golden enhancement

`scripts/testing/scrape_postgres_docs.py` snapshots three allowlisted PostgreSQL
17 tutorial pages (transactions, views, foreign keys), matching the deployed
database major version. It checks robots policy, spaces requests by at least
one second, rejects redirects and oversized/non-HTML responses, extracts only
chapter content and fails on missing source markers. PostgreSQL permits reuse
of documentation under its license; each snapshot includes the required notice.
No recursive crawling, authentication bypass, uploads or model calls occur.

Run locally with a new ignored output directory:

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
  --output tests/results/staging/public-sources-NEW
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

### Promoting reviewed candidates

Candidates only become runnable golden cases after a named person reviews
them. Nothing is approved automatically.

```sh
python3 scripts/testing/promote_golden_candidates.py template \
  --snapshot tests/results/staging/public-sources-NEW --decisions decisions.json
# Reviewer sets "reviewer" and each "decision" to APPROVED or REJECTED.
python3 scripts/testing/promote_golden_candidates.py promote \
  --snapshot tests/results/staging/public-sources-NEW --decisions decisions.json \
  --output reviewed-public-sources-v1.json
```

Promotion re-checks every fixture against its recorded hash, requires a
decision for every candidate, a reviewer name, and at least one approved
answerable and one approved unanswerable case. The output records reviewer,
review time, rejected ids and the hashes of the candidate reports. The former
reviewed-sources model suite is retired. Candidate promotion only writes
reviewed artifacts; it does not call a provider.

For golden enhancement, independently review factual answers against the
recorded source hashes and keep all negatives scoped to their evidence. Add
separate reviewed cases for guidance-versus-law, product-claim-versus-measurement,
metadata-versus-paper-findings, and stale-version conflicts. Run provider-backed
quality gates only through a currently registered suite and with an explicitly
authorized target and budget.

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

| Practice | Existing integration strengthened here | Boundary |
|---|---|---|
| DevOps | Deterministic corpus/operations gates in CI, privacy-safe summaries, code revision and dirty-worktree state in golden-run reports | No automatic deployment or rollback execution |
| MLOps | Separately versioned golden datasets, SHA-256 of exactly consumed fixtures/cases, expected/completed/attempted request counts and paired model identities | No training, registry service or automatic retraining pipeline |
| LLMOps | Explicit complete/passed quality outcomes, 100% refusal and positive thresholds, final refreshed usage/cost reporting even after an aborted query, start/end and abort-phase metadata | Metrics history, dashboards and alerts remain unconfigured; no high-volume latency gate is currently registered |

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
These reports are private test artifacts, not public CI summary content.
Cost-authorized live runs must keep usage attribution enabled; deterministic
offline checks make no provider calls.

### Earlier DOJ reuse analysis

`golden/doj-pdf-seed-v1.json` is a separate 20-case seed set, not part of the
200-case synthetic benchmark. It pins six local PDFs by SHA-256 and includes
14 directly extracted printed disclosure IDs with verified 1-based physical
page references, plus six **identifier-only** insufficient-evidence questions.
These negatives do not assert that the full PDF lacks evidence; they apply only
to the explicitly limited text supplied in each case. Dataset 1 and 2 OCR cases
remain `VISUAL_REVIEW_REQUIRED`; no OCR/visual accuracy pass is claimed.

The seed test validates descriptor integrity only, not end-to-end retrieval.
Visual review remains necessary even for parseable files. PDFs and full
extracted private/sensitive text remain local and ignored. Substantive future
gold answers must say what the document reports, distinguish allegations from
adjudicated findings, and preserve attribution, redactions, uncertainty and
exact page provenance.

### Files batch workflow
The Files batch workflow is covered by frontend Chromium smoke tests: visible-only
selection under filters, eligible screening with workspace/CSRF headers,
explicit review acknowledgement and cancellation, partial approval failure
reporting, and exclusion of unreadable screening results. These use a stubbed
backend; they do not upload documents or make paid provider calls.

## LangSmith tracing

LangSmith is optional. Set `LANGSMITH_API_KEY` and, optionally,
`LANGSMITH_PROJECT` in an ignored environment file, then use
`compose.langsmith.yaml` instead of `compose.langfuse.yaml`. The overlay enables
the Spring profile and sends OTLP traces to LangSmith. Do not combine both
tracing overlays. Default Maven tests and CI require no LangSmith credentials
and send no traces to LangSmith.
