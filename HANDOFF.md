# GenAI RAG MVP Handoff

## Business-case landing in the working tree

The local source introduces invoice review and document answers on the How it
works landing, with separate read-only walkthroughs
and a separate technical map. A previous working tree was deployed to local
`dev_test_2` on 2026-12-07; verify the active release before assuming that
document comparison has been removed.

## Access restriction in the working tree

The current source grants full application access only to local Keycloak
administrators; GitHub/brokered and local non-admin sessions can view How it
works but cannot access workspace pages or APIs. A custom Keycloak image emits
the signed origin claim; build it and restart `rag-service` when deploying to
invalidate old application sessions. The working tree was deployed to local
`dev_test_2` on 2026-12-07; other environments may differ.
GitHub organization membership and the requested 15-minute removal enforcement
are not implemented. Historical deployment notes below do not describe this
uncommitted access policy.

## Authentication configuration update (2026-12-07)

The current working tree removes OAuth2 Proxy and its `rag-proxy` Keycloak
client/bootstrap configuration. Traefik now routes app traffic directly to the
frontend; same-origin OIDC and API requests are handled by `rag-service`, which
authenticates users through Keycloak and enforces API and workspace
authorization. Static frontend assets can be loaded before sign-in; this is not
an edge sign-in gate.

This is a source/configuration change only. No local or preprod services were
restarted or redeployed for it. A running deployment may still have an old
OAuth2 Proxy container, environment secrets, or a persisted `rag-proxy` client
in Keycloak. Recheck the target's active release and containers before treating
it as updated; remove old runtime resources only as a separate, approved
operation. The deployment snapshot immediately below records the earlier
topology, not the current source configuration.

## Fresh preprod deployment (2026-12-05; historical deployment snapshot)

At the user's request, preprod was rebuilt from scratch: all old containers,
project volumes (RAG database, RustFS objects, Keycloak database, Langfuse),
images and old release directories were deleted, and the local SLM benchmark
model volume was removed. The archived RAG dump in
`/home/ubuntu/backups/budget-v33-20261205-1855/` was kept; it is not restore-tested.

- **Release:** `/home/ubuntu/releases/9bf93a7ac14bacc50e15aac07a243238428f3cc7/genai-rag-mvp`, a `git archive` of
  commit `9bf93a7`, Compose project `genai-rag-mvp`, files `compose.yaml` and
  `compose.preprod_test.yaml`, profile `docling`. Images were built on the VM from
  that tree. The env files were copied from the previous release;
  `KEYCLOAK_PROXY_CLIENT_SECRET` and `OAUTH2_PROXY_COOKIE_SECRET` were generated
  on the VM. The local mkcert certificate and CA were copied to
  `platform-core/certs` for `app.localhost` and `auth.localhost`.
- **Models:** Infomaniak only (`RAG_PROVIDER=infomaniak`); no Ollama, llama.cpp
  or MLX services or volumes. The optional external answer model is not
  configured: no officially supported GitHub Copilot endpoint exists for a
  plain Spring AI call (GitHub Models' inference API was retired on 30 July
  2026). Set the three `PREPROD_RAG_EXTERNAL_ANSWER_*` variables to enable an
  OpenAI-compatible endpoint.
- **State at the time of this deployment snapshot:** all services healthy;
  Flyway V34 (advisory budgets V33 and cost-per-query attribution V34) on an
  empty database. Browsers were redirected to Keycloak by OAuth2 Proxy, and
  API calls without a session got 401.
- **Verified on preprod:** `./mvnw -Pall verify` and 48 frontend tests on the
  source tree, and the live `test-users` suite (administrator and two test
  users signed in through OAuth2 Proxy; roles and workspace isolation checked).
  No paid model call was made; answer quality on the new stack was not checked.
- Access: `https://app.localhost/` through SSH loopback forwarding to remote 443.

## Preprod operations GUI rollout

The then-uncommitted `feature/ops-gui-how-it-works` candidate was deployed to
private preprod on 2026-12-05. Its rag-service image is
`sha256:b61c2faaa8620e87ecd3b36a8acf794143480eb3f7a36ab273b01a3d7cb72c9c`
and its frontend image is
`sha256:06219bc62a16811db2a8e05175378cde77fa8976aaea6f312d19276b336c9638`.
They were built from the verified preprod checkout, not a clean commit. The
active base release is `226811c`, with the image override at
`/home/ubuntu/preprod-verification/compose.ops-candidate.yaml`. Both services
are healthy and migrations V29–V32 succeeded. The private database backup at
`/home/ubuntu/backups/ops-gui-20261205-1544/rag.dump` passed archive listing;
no restore was rehearsed. An image rollback alone may not undo schema changes.

A synthetic authenticated Gemma agent answer, its persisted workspace-scoped
diagnostic and planner timing, the browser trace, and the query count passed
live verification. The run recorded seven provider calls and CHF 0.000294645
in known estimated charges, with retry visibility unknown for all seven; this
is not an invoice or a guaranteed complete cost. The temporary workspace was
removed. Ministral was not used. The full candidate verification and 43
frontend browser checks also passed on preprod.

## Workspace operations GUI

The source includes a workspace-authorized Ops metrics API and Operations
page with manual incident notes (Flyway V30). Flyway V31 links newly recorded
generation failures to retained workspace diagnostics. Query execution timing and completion are stored in the
rag-service database (Flyway V29) and retained for 90 days; rejected requests
before execution and measurement write failures are not counted. Completion
does not imply correctness or uptime. The source also exposes recorded
generation diagnostics through the assistant map; new records measure search,
reranking, answer and grounding durations but do not contain a complete execution trace. Provider costs cannot be
attributed per query. Notes remain when linked signals expire, are visible to
workspace members and must not contain secrets or sensitive excerpts. These
The map does not provide complete earlier-stage traces.

New agent diagnostics include planner-call duration and model. Newly recorded
failures may include an observed planner, search or rerank stage. New settings
changes record old and new values atomically, while older history is incomplete.
Per-query cost attribution remains unavailable.

## Deployment-fixed model assignments

Production model execution uses Infomaniak. Answer, planner, embedding,
reranking, grounding, screening and invoice model assignments are fixed by
deployment configuration; query requests cannot select a provider or model.
The assistant displays model provenance for diagnostics but has no model
catalog or selection controls. Offline deterministic models are for tests and
demo use only. No web-search fallback or real-record ingestion is enabled.
Historical instructions below for external-answer overrides and Ollama/llama.cpp
Compose profiles or `*-local` quality suites describe older releases; they no
longer apply to this source tree. Use `RAG_ALLOW_DEV_TEST=1 sh scripts/testing/test.sh eval offline-smoke`
for authenticated offline routing (not quality) or deploy `dev_test_2` and run
`sh scripts/testing/live-gate.sh` for paid Infomaniak-backed quality checks.

## Current state (2026-12-05)

This historical section predates the preprod operations GUI rollout above.
Recheck running containers before another rollout.

- **Latest commit:** `4bb190e`, model provenance, planner safeguards, dated
  Ministral pricing (Flyway V26), and bounded paired streaming evaluation.
  It is committed locally but not pushed; `origin/main` remains `41fd5b5`.
- **Local deployment:** `dev_test_2` was rebuilt from `4bb190e` using
  `scripts/local-development/deploy-dev-test-2.sh`. The application,
  identity provider, extractor and supporting services are running; health
  checks passed and Flyway V26 is applied. Open `https://app.localhost:4443/`
  and click **Sign in**; no SSH tunnel is needed. Persistent volumes were
  preserved. No local test suites or paid evaluations were run.
- **Preprod:** remains the healthy `41fd5b5` release. The optimization commit
  and V26 have not been deployed there. Its app is private at
  `https://app.localhost/` through an SSH loopback tunnel to remote port 443.
- **Verification:** the optimization source passed 655 tests on preprod with
  existing full coverage floors, plus 20 Chromium checks twice. These are
  candidate-source tests, not proof that the active preprod app runs the
  optimization commit.
- **Planner recommendation:** the revised prompt passed all three provider
  semantic cases with Gemma in both preprod runs. Ministral still failed
  cases and later failed 2 of 4 live HSLU positives; Ministral is no longer
  used (2026-12-05). Keep Gemma as the only answer and planner model. The
  deployed preprod overlay still lists Ministral as an optional answer model
  until the next release removes it.
- **Remaining release gate:** the 44-request `preprod-model-comparison`
  application evaluation is implemented but not run. It requires an approved
  preprod candidate rollout with V26 and response provenance. No new hosted CI
  run was triggered for `4bb190e`; testing remains preprod-only.
- **Document fixtures:** `tests/evaluation-documents/synthetic-epstein/`
  contains two explicitly fictional PDFs, not real Epstein records. This
  directory is untracked, excluded from the commit and Docker build, and has
  not been uploaded or indexed. Web-search fallback remains unimplemented.

## Historical project snapshot (through 2026-12-04)

This file is a working handoff, not the canonical setup guide. Some entries
record earlier verification; use `README.md` and `docs/` for current operating
instructions.

- **Usage attribution and live-agent hardening (2026-12-04):** committed as
  `7229b4f` and deployed to preprod (Flyway V25, services healthy). The first
  preprod smoke failed: the harness sent usage headers on `/api/me` during
  sign-in, and `UsageContextFilter` answers 403 to non-administrators. The
  harness now sends them only after sign-in for an account with `ROLE_ADMIN`,
  repeats a request only after a 429 or, for `GET`, a 502/503/504, and no
  longer prints response bodies. The agent route limit is configurable through
  `RAG_AGENT_QUERY_RATE_LIMIT_PER_MINUTE` (default 30, per client/minute).
  Preprod state checked 2026-12-04: `rag.dump` and `keycloak.dump` under
  `/home/ubuntu/backups/7229b4f-20261204T210248Z/` both list with
  `pg_restore -l` (a restore was not rehearsed); the stack runs without the
  Langfuse overlay; the release directory was filled by `rsync` from a working
  tree, so it also holds local-only files (`.idea`, `.venv-mlx-whisper`,
  `.mlx-whisper-cache`, `.sonar`, `target`) and is not a Git checkout.
- **Preprod verified (2026-12-04, `0963075`):** the bounded smoke passes as the
  realm administrator with every provider call attributed to its run and suite
  (10 calls, about CHF 0.0004). Streamed query routes now count against the
  per-minute query limits; the smoke checks this with blank questions that
  cost no provider call. `rag-service` runs image
  `genai-rag-mvp:09630758100ad11c5f3861cdf1f7be791066ad83` with a matching
  revision label; the previous image is tagged `previous-7229b4f` (same Flyway
  V25, so rollback is a retag and recreate). Trace export is off
  (`RAG_TRACING_SAMPLING_PROBABILITY=0` in the remote `.env.preprod_test`,
  original saved beside the dumps) because the Langfuse overlay is not
  deployed. Commits `7229b4f`, `c370de6` and `0963075` are local only; the last
  CI run on `origin/main` (`311c51d`) failed on a Maven Central download.

- **Document metadata work in progress:** New indexing can stage text statistics
  and optional Docling-reported PDF page, PPTX slide, picture and table counts across review
  and expose them through a workspace-scoped statistics endpoint and Files UI.
  Generation receives the statistics for retrieved documents, and source
  disclosures show the same values; model-generated answers remain fallible.
  New PDFs may also carry conservative, converter-derived page references for
  unambiguous passages. This is not deployed to preprod; comprehensive graphics
  and citation or quotation counts remain unimplemented.
- **Current preprod status (2026-12-02):** The designated preprod stack was
  deployed and passed the authenticated Infomaniak provider smoke. The smoke's
  temporary Keycloak callback allow-list entry was removed after the run.
  PR #4 and PR #5 have since merged; verify whether the temporary VM still
  needs shutdown.
- **Retrieval stage + document-store removal (branch `feature/option-3-domain-driven-microservices`, committed):**
  The orphaned `document-store-service` (never routed by frontend/Traefik) was
  removed from the reactor, Compose and CI. rag-service now has an explicit
  `retrieval` package: `Retriever`/`HybridRetriever` performs query
  preparation (`QueryPreparation`, identity by default), cached embedding,
  hybrid search with metadata filters through the narrow `ChunkSearch` port,
  dedup, and rerank. Not deployed.
- **Phase 3 – Generation stage (committed):** new `generation`
  package in rag-service: `Generator`/`GroundedGenerator` (context
  augmentation → LLM → grounding check → answer cache → sources) and
  `AssistantPrompt` (mode + active self-improvement prompt). `RagService` is a
  thin orchestrator (guardrails → `Retriever` → `Generator`); its old
  convenience constructors are kept for tests. Not deployed.
- **Phase 3b – Generation clean-up (committed):** `RagQueryCache` moved to
  a `cache` package; `ChatModel`/`GroundingVerifier` ports moved from `model`
  to `generation` (model adapters implement them; no cycle); `AssistantPrompt`
  is a Spring bean injected into `GroundedGenerator`, and `GenerationRequest`
  carries the assistant mode. Mode validation still fails with 400 before
  retrieval. No behaviour change.
- **Phase 4A – Service merge (committed):** `file-service` was merged into
  `rag-service`, which now owns all three stages (Data Preparation, Retrieval,
  Generation) plus OIDC, workspace authorization, and Flyway in one process.
  Embedding is called in-process; the `/internal/**` routes, the internal
  security chain, and `RAG_INTERNAL_SERVICE_TOKEN` were removed. Compose,
  overlays, nginx (proxies to `rag-service:8080`), CI, Dockerfile, and scripts
  were updated. `./mvnw -q verify` is green. Not deployed.
- **Phase 5 – Data Preparation package (committed):** the ingestion
  classes (`DocumentUploadService`, `IndexingJob*`, `TextChunker*`,
  `StorageQuotaService`, `LocalDocumentIndexer`, `IndexingConfiguration`)
  moved from `service` to `preparation`; Docling and scanners stay in
  `storage`. ArchUnit enforces preparation → retrieval → generation
  boundaries. `/api/pipeline-info` adds an additive `stages` field (name,
  package, components); `demo.html` labels each stage with its package. Not
  deployed.
- **Phase 6 – Test gate and structure (committed as `7626108`):** the remaining
  `service` classes were split by feature: `service` keeps query and agent
  orchestration, `improvement` holds feedback and the self-improvement loop,
  `document` holds document content, comparison, invoice extraction, and the
  document-access adapter. ArchUnit keeps the stages independent of both
  feature packages. The hand-maintained `file-service-integration-schema.sql`
  was removed; all PostgreSQL integration tests now run the real Flyway
  migrations. The `Frontend*SmokeTest` classes (tag `frontend`, `sh
  scripts/testing/test.sh frontend`) load the demo, Files, and Assistant
  pages in headless Chromium with the Nginx security headers and a stubbed
  backend; CI installs Chromium and runs it, which has not yet been observed
  on a GitHub runner. No behaviour change. Not deployed.
- **Phase 7 – Typed query outcomes (committed `0e304bf`):** `RagService` and
  `AgentService` share an internal `QueryExecutionResult` with typed
  outcomes (no evidence, answered, refused, etc.) used for agent steps and
  traces; the API response is unchanged. Not deployed.
- **Optimisations (parallel retrieval and settings cache committed `0e304bf`):** `HybridRetriever` searches multiple
  planned queries (max three) concurrently on virtual threads with OTel
  context propagation and query-ordered merge; a failure cancels the rest.
  `JdbcImprovementStore` caches retrieval config and active prompt per
  workspace (Caffeine, `RAG_IMPROVEMENT_SETTINGS_CACHE_TTL`, default 30s),
  evicting on local writes. Legacy `RagService` constructors kept for tests.
  `./mvnw -B -Pall verify` is green. Not deployed.
- **Ingestion cleanup (committed):** `DocumentStore` is now read/delete
  only; the unused duplicate write path (`save`, stale-embedding lookup,
  `updateEmbedding(s)`, legacy-workspace overloads) was removed from
  `JdbcDocumentStore`, leaving `IndexedChunkStore` as the only chunk writer.
  Measured on pgvector 17 and dropped as not worth it: computing
  `size_bytes` in the INSERT (≈0.5 ms/chunk saved) and a running quota
  total (the `SUM` takes 27–50 ms at a full 1 GB owner).
- **Runtime tuning (committed):** the Hikari pool is explicit and
  configurable (`RAG_DB_POOL_MAX_SIZE`, default 20 per replica, was the
  implicit 10) to cover parallel retrieval, two indexing workers, and
  uploads. Known pool pressure: `DocumentUploadService.upload` holds a
  connection and the owner advisory lock during the S3 write (by design, for
  quota serialization); moving the write out of the transaction needs a
  separate redesign. Tracing sampling stays at 1.0 for Langfuse; Docling's
  6g limit is unchanged until usage is measured.
- **CI speed (committed, not yet run on GitHub):** `ci.yml` runs `maven`,
  `frontend smoke` (Playwright browser cache), and `build images` (Buildx
  bake with GHA layer cache) in parallel; an aggregate `verify` job keeps
  the ruleset's required check name and fails unless all three succeed.
  Validated with `actionlint`, a local bake, and a clean-clone frontend run.
- **Generation cost (committed):** no behavior change. Each uncached query
  already makes one answer and one grounding call, skips the LLM without
  evidence, and caches grounded answers by workspace, prompt, question, and
  evidence. A negative cache for ungrounded answers would block successful
  retries, so it waits for data: `RagService` now counts
  `rag.query.outcomes{outcome}`. Revisit when the ungrounded share and
  repeat rate are known.
- **Indexing job leases (Phase 8, committed):** V21 adds
  `indexing_jobs.lease_expires_at`. `IndexingJobStore.claim` returns a
  `Claim` whose attempt number fences every PROCESSING write (stale writes
  raise `LeaseLostException`; `handleFailure` returns false).
  `IndexingLeaseKeeper` renews held leases; startup and a 30 s sweep
  reclaim only expired leases (previously startup requeued every
  PROCESSING job, unsafe during rolling restarts). A stale worker stops
  without failing the job or deleting artifacts. A stale index publish is
  still possible but idempotent (same job ID and chunk artifact). The 1 s
  queue poll is unchanged: it is one indexed query per second.
- **Progressive Web App (committed):** Assistant and Files are
  installable (`manifest.webmanifest`, PNG/SVG/maskable icons). `sw.js`
  precaches the static shell and serves it network-first with an offline
  page; API/OIDC/logout paths are never intercepted or cached. Subresources
  are intercepted by allowlist; `pwa.js` shows an offline banner and a
  **Reload** update notice instead of a silent `skipWaiting` (the image build stamps
  `VERSION` in `sw.js` with a hash of `public/`). Nginx serves
  `sw.js` and the manifest with `no-cache`; the CSP is unchanged. Covered by
  two `FrontendSmokeTest` cases (installability, offline shell, no API in
  cache). The demo page is excluded.
- **Virtual threads (uncommitted, deployed to dev_test):** rag-service and
  extractor-service set `spring.threads.virtual.enabled: true`, so request
  threads blocked on model, Docling, or S3 calls no longer hold a Tomcat
  platform thread. The bounded `indexingTaskExecutor` is unchanged. The
  in-memory `RateLimitFilter` stays per instance because every compose
  deployment runs one replica; move it to Redis before scaling out.
- **Legacy paths removed (committed `4ba5afc`):** the duplicate ingestion aliases
  `POST /api/documents` and `POST /api/documents/s3` (and their rate-limit
  entries) are gone; use `/api/indexing-jobs` and `/api/indexing-jobs/s3`,
  as the frontend already does. Production fallbacks that silently used the
  legacy workspace (`RagService.query(request)`,
  `DocumentUploadService.upload(file[, workspace])` with a placeholder
  subject) are removed; callers pass the workspace and uploader. The legacy
  workspace row from V7 and its constant remain because migrated data lives
  there. `GET /api/documents` and the other `/api/documents/*` routes are
  current and unchanged.
- **Search SQL (measured, no change):** `EXPLAIN (ANALYZE, BUFFERS)` of the
  hybrid search on a migrated pgvector 17 database with 20,400 chunks in 8
  workspaces: 37 ms total; the vector branch currently plans an exact scan
  (27 ms) because it is cheaper than HNSW at that size. With seq scan and
  sort disabled, the same query uses `chunks_embedding_hnsw_idx` (the
  `params` CTE becomes an InitPlan parameter), so the planner switches to
  HNSW as the table grows. Final re-join is 20 primary-key lookups. No
  index or `ef_search` change is justified; re-check at production volume.
- **Layout (after Phase 4A):** The Maven reactor has five
  application/shared modules, `rag-services/shared-libs-and-api`,
  `rag-services/shared-spring-common`, `rag-services/shared-docling-client`
  (shared Docling client), `rag-services/rag-service`, and
  `rag-services/extractor-service`, plus
  the standalone `tests/rag-evaluation` module. Shared infrastructure
  configuration lives under `platform-core/`; root `compose.yaml` is the
  canonical full-stack definition. `rag-service` owns Data Preparation,
  Retrieval, Generation, the model providers, OIDC, workspace authorization,
  and the Flyway schema. The separate `frontend-service` serves Assistant,
  Files, and landing assets, checks landing sessions with `/api/me` and full
  access with `/api/page-access`, and proxies
  same-origin API/OIDC routes to rag-service. Compose routes public app ingress through frontend-service and
  publishes no RAG host port. No deployment or push was performed.
- IntelliJ-ready Maven project at this repository root: Java 27, Spring Boot 4.2.0, Spring AI 2.1.0, PostgreSQL/pgvector. Tests are grouped by JUnit 5 `@Tag` and selected through Maven profiles (`unit`, `integration`, `security`, `load`, `error`, `negative`, `all`); `scripts/testing/test.sh` is a friendly wrapper. The default `./mvnw test` run excludes `integration` and `load`. `./mvnw verify` enforces JaCoCo coverage floors for `rag-service` (73 % lines / 56 % branches by default, 85 % / 65 % with `-Pall` as in CI); `RagPipelineContextIntegrationTest` (tag `integration`) starts the full application on pgvector with offline models and in-memory object storage and runs one document from ingest through approval to a cited answer.
- Infomaniak AI Services chat and embeddings use the OpenAI-compatible API. Configuration is in `.env.example`; account-specific API token, product ID, model IDs and embedding dimension must be supplied in the appropriate ignored environment file.
- The Compose stack is deployed on the Infomaniak VM using PostgreSQL/pgvector, RustFS, and the Spring Boot app. The database, API, S3 API, and RustFS console bind to loopback only; use an SSH tunnel to access them. Bucket initialization is automatic.
- Portainer CE 2.45.2 is included in Compose for container management, published on loopback port 9443 with persistent state. Its first-run administrator account must be created promptly after launch.
- The deployed `.env` selects `RAG_PROVIDER=offline` because no Infomaniak AI credentials were configured. The generated Compose credentials are in the ignored local `.env` (mode 600) and the remote `/home/ubuntu/genai-rag/.env` (mode 600); do not commit or print them.
- Local Docker development now uses Traefik as its only published app and Keycloak entry point, with locally trusted mkcert HTTPS at `https://app.localhost` and `https://auth.localhost`. `compose.dev_test.yaml` selects Ollama for chat/embeddings/planning and llama.cpp for reranking, regardless of provider credentials in `.env`; `compose.langfuse.yaml` adds tracing and does not select the AI provider. Generate ignored local certs with `./scripts/local-development/setup-local-tls.sh`. This models TLS termination but does not configure or deploy production Traefik, public certificates, firewall rules, or Keycloak production mode.
- Test environments are separated by profile: local `dev_test` uses `.env.dev_test` plus `compose.dev_test.yaml` and `compose.langfuse.yaml`, forcing local routing to the containerized Ollama, Whisper, and llama.cpp services (profiles `local-models` and `llama-reranker`); no model runs on the host OS in `dev_test`. VM `preprod_test` uses a VM-only `.env.preprod_test` plus `compose.preprod_test.yaml` and `compose.langfuse.yaml`, explicitly selects Infomaniak, and must only be applied to a designated pre-production VM. Langfuse credentials are unique per environment and stay in the corresponding ignored env file. The designated preprod VM is the only VM using this profile.
- The `.github/workflows/ci.yml` workflow validates Compose, runs the Maven suite, and builds the `rag-service`, `frontend`, `extractor-service`, and custom `keycloak` images. It makes no provider calls, publishes no images, and does not deploy. A `main` ruleset requiring the CI `verify` check and three CodeQL checks was recorded on 2026-12-02; on 2026-12-04 the GitHub API reported no branch protection, no rulesets, and CodeQL default setup not configured, so `main` is currently unprotected. `DocumentIngestionPipelineTest` exercises text, PDF, Office, and image extraction through a controlled Docling adapter, plus synthetic audio transcription with controlled adapters; all paths pass through screening and explicit approval before indexing. `RagServiceLoadTest` uses stubbed providers and storage and makes no network calls. Optional live evaluations are opt-in JUnit suites and may incur Infomaniak charges.
- The standalone Maven module at `tests/rag-evaluation/` replaces the former evaluation harness; offline support tests run by default, while authenticated RAG, agent, HSLU, browser, and pre-production evaluations require the `evaluation` profile. Run a suite with `sh scripts/testing/test.sh eval <suite>`. The HSLU corpus remains in `tests/evaluation-documents/hslu/`; synthetic agent fixtures are in `tests/evaluation-cases/`. The RAGAS wrapper uses JUnit to collect local application answers and retrieved passages before invoking the separate MLX RAGAS scorer. Local suites verify provider routing before creating data and clean up temporary workspaces/uploads.
- `scripts/testing/pre-push-dev-test.sh` is an optional manual local gate; `.githooks/pre-push` has been removed. The script selects tiers based on changed paths, uses local Ollama/llama.cpp, and does not call Infomaniak. Run it explicitly when desired. The slower model-backed suites (HSLU ingestion, RAGAS, and the multi-question agent evaluation) remain available through `sh scripts/testing/full-gate.sh`. GitHub CI does not deploy to the Mac or a VM; pre-production remains operator-managed.
- `dev_test` models now run in Docker (CPU only): `ollama` with `gemma4:e2b-it-qat` and `embeddinggemma:300m` (pulled by `ollama-init` into the `ollama-models` volume, context 8192), `whisper` (faster-whisper `small` int8 on port 18766, same API as the MLX helper, token `RAG_MLX_WHISPER_API_TOKEN`, 60-second socket timeout), and llama.cpp reranking. RustFS has a `/health/ready` healthcheck and `s3-init` waits for it to be healthy; CI validates the merged Compose config for every profile/overlay combination. Docker Desktop memory was raised to 16 GB. Quality and speed are lower than the former host MLX/Metal route; switching embedding models requires an embedding reindex of existing workspaces.
- `rag-services/extractor-service` (profile `docling`, no published port) exposes `POST /api/extractions` `{"key":...}`: it reads the object from RustFS, converts it with Docling, writes `extracted/<key>.md`, and returns the Markdown. It requires bearer `EXTRACTOR_API_TOKEN` (32+ characters), skips ClamAV, and is called by rag-service when `EXTRACTOR_BASE_URL` is set (see the 2026-12-04 entry). It limits objects to 100 MiB, answers `503` beyond `EXTRACTOR_MAX_CONCURRENT` (default 2) parallel extractions, and requires `S3_ACCESS_KEY`/`S3_SECRET_KEY` (no defaults).
- Apple Silicon local transcription is wired as an optional host-side MLX Whisper service for `RAG_PROVIDER=ollama`; `scripts/local-models/setup-mlx-whisper.sh` installs its Python 3.12 environment/FFmpeg, generates a local bearer token, and pre-downloads the configured checkpoint; `scripts/local-models/run-mlx-whisper.sh` starts the loopback-only service. The default `whisper-large-v3-turbo` model is cached under ignored `.mlx-whisper-cache`. Docker reaches it through `host.docker.internal`; it is serialized to one inference at a time and clears the MLX cache after each request to limit unified-memory contention. The Python dependencies and FFmpeg are installed on this 24 GB Apple Silicon notebook; a local synthetic speech transcription returned the expected text. Concurrent peak-memory stress with other active models has not been measured.
- A separate local RAGAS evaluator uses `mlx-community/Qwen3-8B-4bit` via MLX-LM on `127.0.0.1:18800`, with pinned RAGAS/MLX-LM dependencies, an isolated Python environment and model cache, telemetry disabled, and a synthetic fixture. It accepts evaluation JSON containing question, response, retrieved contexts and reference, scores faithfulness/context recall/context precision/factual correctness, and writes metric-only results to ignored `tests/results/ragas/`. A live two-row synthetic evaluation passed: the correct answer scored 1.0 faithfulness/factual correctness and the deliberately incorrect answer scored 0.0; aggregate faithfulness and factual correctness were 0.5, while context recall and precision were 1.0. The evaluator is not wired to collect application responses automatically; concurrent peak-memory behavior with other active model inference remains unmeasured.
- Keycloak/OIDC and workspace isolation are implemented locally but have not yet been deployed to the existing VM. Compose now includes Keycloak; V7 backfills existing documents and indexing jobs into the legacy workspace. Browser login, Bearer JWT API access, private personal workspaces, member sharing, and workspace-scoped retrieval/indexing are covered by tests. Do not apply V7 to the deployed database until an explicit migration/deployment is approved.
- The document review gate is implemented locally in V12 but has not been applied to the VM. New indexing requests (`POST /api/indexing-jobs/s3`) now scan uploaded bytes with the private Compose ClamAV service before extraction, then return exact quoted evidence, validated line/page locations, indicator categories, and uncertainty/missing context; no fraud/safety verdict is returned. Workspace-owner approval remains required before indexing. The UI system map shows the ClamAV scan, extraction/transcription, evidence-screening model, and approval gate. Malware detections, scanner outages, and offline AI screening fail closed. Do not apply V12 or deploy without explicit approval.
- The `/files` page is the workspace-scoped file library. It provides multi-file/folder upload, search and status/type filters, bulk screening/deletion, per-file screening/retry, approval/rejection, invoice extraction, exact-paragraph comparison, indexed-text chunk inspection, and deletion. Workflow tabs summarize files needing review, in progress, and searchable; a selected-file details pane shows screening evidence, status, and contextual actions. The Assistant and Files pages share primary navigation and the active workspace through `sessionStorage`. The library displays storage usage, status/retry details, and screening evidence/uncertainty; `/api/pipeline-info` and the assistant UI disclose the configured Infomaniak Whisper, local Apple MLX Whisper, or unavailable transcription route. The assistant's System details map explains the purpose of the core components and user workflows, plus the local verification → CI publication → manually triggered VM deployment boundary. Original binary preview and playback are not yet exposed by the API. Frontend assets live in `frontend-service/public/`; the Nginx container serves them and proxies API/OIDC paths to rag-service, where file data and actions remain authenticated and workspace-scoped. The former demo hostname redirects to the registered app origin; the authenticated landing page guides a fictional invoice through the real workspace workflow. The Files sign-in shortcut retains its redirect to `/files`. This extraction is local and has not been deployed.
- Provider-operation hardening is implemented locally: Infomaniak calls have configurable request/connect/read timeouts, one default retry, a shared per-process fail-fast concurrency limit, and Micrometer latency/error/rejection metrics. Whisper has an overall configurable deadline and dynamically caps each request timeout to its remaining budget. The bounded indexing executor reports active/queued/capacity metrics; rejected enqueue requests are marked failed and return 503. Persisted queued jobs rejected during startup recovery remain queued and are retried periodically in bounded batches that exclude already-dispatched IDs; synchronized dispatch reservations prevent API/recovery races. `/actuator/metrics` is exposed but remains subject to authentication. No deployment was performed.
- `IndexingJobWorker` depends on the shared `IndexingTarget` port rather than `RagService`; it scans, parses, screens, and waits for review. Extracted text is staged in RustFS as `content_ref`; after approval, the approved text is chunked and the ordered chunk artifact is staged as `chunks_ref`. `LocalDocumentIndexer` implements `IndexingTarget`: it embeds the chunk texts in-process with the configured embedding model and `IndexedChunkStore` writes documents, chunks, and vectors to pgvector under a workspace-owner advisory lock that enforces the quota. Temporary artifacts survive bounded retries and are deleted on completion, rejection, or terminal failure. Since Phase 4A there is no service-to-service token or internal endpoint; rag-service is the OIDC/workspace-authorization edge and sole Flyway owner. Jobs remain at `CHUNKING`/`REINDEXING` until embedding and storage complete. Microsoft describes ingestion and serving as logical subsystems, not a mandatory microservice split; agentic retrieval should be exposed as bounded search operations and may iterate before answering. VM deployments remain operator-managed; verify schema and release state separately before assuming parity.
- RAG query caching uses private Redis as a shared L2 cache with bounded in-process L1 caches. Embeddings are keyed by model and search text; verified answers are keyed by workspace, effective question/profile, and ordered source citations. Retrieval/reranking remain fresh on every request. Local capacity (`RAG_CACHE_MAX_ENTRIES`), expiry (`RAG_CACHE_TTL_SECONDS`), Redis memory (`RAG_CACHE_REDIS_MAX_MEMORY`), timeouts, and Micrometer hit/miss/eviction/error metrics are configured. Redis is ephemeral and not published to the host; failures are logged and counted while the request continues through normal RAG behavior. Provider-managed prompt caching remains opportunistic because no documented Infomaniak API toggle was established. No deployment was performed.
- Ollama context size is configurable with `RAG_OLLAMA_CONTEXT_TOKENS` (default 32,768; accepted range 1,024–131,072), applied to local chat/planner/screening/grounding requests, and displayed in the authenticated Models in use UI. Unit/config tests pass. A Playwright browser E2E and CI job verify the configured 65,536-token value without making model inference calls; CI will run it on pushes and pull requests.
- Local Ollama mode can use the Hugging Face `paulalesius/Qwen3-Reranker-0.6B-GGUF` Q6_K model through a private llama.cpp Compose service by setting `RAG_OLLAMA_RERANK_PROVIDER=llamacpp` and enabling `COMPOSE_PROFILES=llama-reranker`. The reranker service downloads the GGUF on first startup and caches it in a named volume. The local service successfully loaded the model and ranked a synthetic two-passage query; its healthcheck uses port 8081. The current local `.env` selects this provider. No VM deployment or workload-quality/parallel-capacity evaluation was performed.
- Local document extraction now scans source bytes with ClamAV, then sends PDF (including scanned pages), DOCX/XLSX/PPTX, and PNG/JPEG files to the private Docling service for Markdown conversion. The Docling Compose service is opt-in via `docker compose --profile docling up -d`, has no published host port, disables callbacks and remote services, uses one worker, and caps inputs at 100 MiB/200 PDF pages. It replaces both PDFBox and Tesseract; these libraries and runtime packages were removed. The app caps Docling output at 5 million characters and the JSON response at 40 MiB; Compose configures a 300-second service wait and a 310-second app HTTP timeout. Text screening and explicit owner approval remain required; screening uses 100,000-character overlapping requests. The service image is CPU-only and approximately 4.4 GB; model artifacts may download on first startup. Compose sets `mem_limit: 6g` on the Docling service to bound its memory; when the optional Langfuse stack is also running, pause it (`scripts/local-development/langfuse.sh pause`) before large conversions to avoid Docker OOM.
- End-to-end OpenTelemetry tracing is implemented with Micrometer's OTel bridge and OTLP export. Both `dev_test` and `preprod_test` include `compose.langfuse.yaml`, which runs Langfuse and its dedicated PostgreSQL, Redis, and ClickHouse services and stores event/media objects in separate buckets on the existing RustFS service. The Langfuse UI binds to loopback. Langfuse initializes a separate user/project per environment and ingests traces with the project's Basic authorization value from its ignored env file; telemetry is disabled for Langfuse itself. A local live check confirmed application spans persisted in ClickHouse. Agent planning, RAG retrieval/reranking/answer/grounding, OCR/vision and indexing stages have nested spans. Migration V15 persists W3C trace context on indexing jobs to correlate asynchronous screening, approval and indexing across restarts. Custom spans omit user prompts, document text and workspace IDs. No deployment was performed.
- Local migration V16 adds workspace/caller-scoped idempotency hashes for uploads and indexing requests, persisted retry counters/due times, and retry/dead-letter states. Optional `Idempotency-Key` headers replay matching upload/job requests and reject payload mismatches. Failed S3 metadata registration triggers object cleanup compensation. Indexing retries network and provider 429/5xx failures up to four total attempts with 5/10/20-second backoff; permanent failures stay `FAILED`, exhausted transient failures become `DEAD_LETTER`, and Whisper failures are not automatically retried. Retry state is visible in the UI and job API response. This change is local and V16 has not been applied to the VM.
- Upload limits are enforced by a multipart batch endpoint: at most 100 files, 100 MiB per file, and 500 MiB aggregate. The parser and transcription paths allow up to 5 million extracted characters; screening sends overlapping windows capped at 100,000 characters, so large files may require up to about 50 model calls. Approved text and post-approval chunk artifacts are staged in RustFS; only `content_ref` and `chunks_ref` are stored on the job. Migration V19 adds `chunks_ref` and updates payload constraints. V18 and V19 have not been applied to a local or remote database; no deployment, commit, or push was performed.
- Approved chunking size and overlap are configurable in rag-service through `RAG_CHUNK_SIZE` (default 800 estimated CL100K tokens) and `RAG_CHUNK_OVERLAP` (default 100). RAG keeps its independent limits of 10,000 chunks, 10 million aggregate chunk characters, and a 32 MiB staged artifact; settings must also respect the selected embedding provider's per-input token limit. Existing documents need reprocessing for changed boundaries.
- `POST /api/indexing-jobs/s3` reads UTF-8 text and sends PDF, Office, and PNG/JPEG originals to the private Docling service for Markdown extraction after ClamAV scanning; approved text is staged in RustFS and indexed in PostgreSQL while original files remain in RustFS.
- `RAG_EMBEDDING_DIMENSIONS` drives the Flyway `halfvec` column and both online/offline embeddings. It must match the embedding model output and be at most 4000 for the halfvec HNSW index. `EmbeddingDimensionCheck` fails startup when the stored column dimension differs from the active provider's dimension (Ollama uses `RAG_OLLAMA_EMBEDDING_DIMENSIONS`, default 768). Changing the dimension needs a fresh database plus `POST /api/documents/reindex-embeddings`; reindex alone handles model changes at the same dimension. V22 adds `chunks_document_id_idx`.
- `./mvnw clean test -q` passed after the module relocation, with the shared-database integration suite previously passing 23 tests. Base Compose configuration validated and both application images rebuilt successfully on 2026-11-30. Previous live evaluation results (9/9 suite checks), local RAG evaluation (3/3), local agent evaluation (10/10), and the authenticated context-UI browser test passed before the migration. The replacement JUnit module's five offline validation tests pass; the opt-in live/browser suites have not been run after migration. The initial local pre-push attempt failed when ClamAV was OOM-killed while Langfuse was consuming Docker memory. After pausing Langfuse and restarting ClamAV, the local dev_test services became healthy; RAG smoke (3/3), authenticated context/session browser checks, and the full upload-review-index-answer browser flow passed. The HSLU evaluation subsequently passed all 6 cases in 17m30s and removed its temporary workspace records. RAGAS was not run because its optional MLX evaluator and model cache are not installed; the full local gate has not been rerun. No remote VM deployment has occurred.
- Resilience/infra hardening (2026-12-04, deployed to local `dev_test`, eval `rag-local` passed): both services set S3 client timeouts (`app.s3`: connect 5s, socket 60s, API call 5m); upload validation and hashing run outside the database transaction, while the quota advisory lock, S3 PUT and record write stay inside it; the indexing pool is configurable via `RAG_INDEXING_WORKER_THREADS` (default 2) and `RAG_INDEXING_QUEUE_CAPACITY` (default 100); the frontend image stamps `sw.js` with a build ID so service-worker caches roll over per build; Keycloak has a `/health/ready` healthcheck that `keycloak-admin-init` waits on; `DATABASE_PASSWORD` is required (no default); CI also validates the LangSmith overlay. The UI script and styles live in `assistant.js`/`assistant.css`, and the CSP is strict `script-src 'self'; style-src 'self'` with no inline code.
- Hardening follow-up (2026-12-04): rag-service, extractor-service and frontend run with `no-new-privileges` and `cap_drop: ALL`; extractor-service and frontend also have a read-only root filesystem with a `tmpfs` at `/tmp` (rag-service keeps a writable filesystem because multipart uploads spool up to 500 MiB to disk). `sw.js` precaches with `cache: 'reload'` and includes the maskable and Apple touch icons; the frontend image ships precompressed `.gz` assets (`gzip_static`). `S3DocumentReader` rejects an object whose declared length exceeds 100 MiB before reading it. The CI `images` job skips the build on pull requests that change only docs, evaluation tests or agent instructions. Shell assets stay network-first: cache-first was rejected because a new page could run against the previous build's script until the update notice is accepted.
- Streaming, extractor wiring and digest pinning (2026-12-04, deployed to local `dev_test`; `rag-local` and `extraction-local` evals passed): `POST /api/query/stream` and `POST /api/agent/query/stream` send server-sent events (`step`, `draft`, then `result` or `error`); the UI shows the draft with a dashed border while it is checked and replaces it with the verified result, so an ungrounded draft is retracted. Ollama streams piece by piece (`OllamaStructuredChatModel`); offline delivers the draft once (Infomaniak streaming was added later, see the current-focus entry). A client disconnect stops the Ollama generation. With `EXTRACTOR_BASE_URL` set (`dev_test` does), `S3DocumentReader` scans with ClamAV and then calls extractor-service through `ExtractorClient` with `store:false` and the scanned ETag; other environments still call Docling directly. All third-party Compose and Dockerfile base images are pinned by digest and `.github/dependabot.yml` proposes weekly updates. New eval suites: `extraction-local` / `extraction-live` (generated one-page PDF through the extractor).
- Live verification on `dev_test_2` (2026-12-04, Infomaniak, started with `--profile docling`, `EXTRACTOR_BASE_URL=http://extractor-service:8080` and `RAG_GUARDRAILS_DENIED_TOPICS="synthetic blocked marker"` in the shell): `rag-live`, `agent-live`, `extraction-live` and `hslu-live` passed; `./mvnw -Pall verify` (427 rag-service tests) and the 12 frontend smoke tests passed. The `dev_test` stack was stopped and removed first; its volumes were kept. Fixed on the way: single-file uploads from the Files page returned 400 (`/api/uploads/batch` dropped a lone empty `relativePaths` value and split paths at commas); evaluation fixtures now resolve from the repository root, the abstention matcher accepts the app's own wording, and the agent comparison fixtures are uploaded files. `compose.yaml` passes `RAG_GUARDRAILS_DENIED_TOPICS` through to rag-service. Known gaps: on `dev_test` the small `gemma4:e2b-it-qat` planner returns one comparison ID for ordinary questions, which the plan validation rejects with 502, so agent mode and `agent-local` fail there (direct chat works; `local-model-browser` passes with `-Drag.evaluation.agentic=false`); an agent comparison of documents indexed from text only (no stored original) failed the whole query with 404 — fixed afterwards: the comparison step is now reported as skipped and the answer comes from search. `agent-live` also checks the streamed agent endpoint, and the new `browser-live` suite (upload on the Files page, ask on the Assistant page with the agent on) passed on `dev_test_2`.
- **Current focus (2026-12-04): `dev_test_2` is the working environment; `dev_test` is deactivated.** Deploy with `sh scripts/local-development/deploy-dev-test-2.sh` and test with `sh scripts/testing/live-gate.sh` (deploys, then runs `rag-live`, `agent-live`, `extraction-live`, `browser-live`, `hslu-live`; all five passed, about 4 minutes, paid Infomaniak calls). The deploy script sets `--profile docling`, `EXTRACTOR_BASE_URL`, the guardrail marker and `RAG_TRACING_SAMPLING_PROBABILITY=0` (no Langfuse on this stack; the span-export errors are gone), so no `dev_test_2` file changed. `dev_test` scripts and `*-local` suites stop unless `RAG_ALLOW_DEV_TEST=1`; the `dev_test` descriptions elsewhere in this file are the committed configuration, not a running stack, and its volumes were deleted. Infomaniak answers now stream piece by piece with incremental redaction (`ProviderTextRedactor.Incremental`, `InfomaniakAiModels.streamAnswer`); every Infomaniak answer, streamed endpoint or not, uses the streaming call. `RAG_OLLAMA_PLANNER_MODEL` optionally selects a larger local model for agent planning (blank = chat model). Extraction through extractor-service versus direct Docling showed no measurable difference on a one-page PDF (two runs each), so the extractor route stays on. Docker Desktop was limited to 10 GB at this point (raised to 12 GB later the same day): the stack used 7.1 GB after the gate, and Docling alone may grow to its 6 GB cap. Homebrew `llama.cpp` was installed on the Mac during an abandoned host-model attempt and is unused.
- **Preprod deployment (2026-12-04):** the working tree (uncommitted at the time) runs on the preprod VM from `/home/ubuntu/releases/20261204-1500/genai-rag-mvp` (same Compose project `genai-rag-mvp`, same volumes); use that path as `RAG_PREPROD_REMOTE_DIR`. Flyway went from V20 to V22; the database held no documents. Passed against it: `environment-test.sh preprod_test` (smoke), and `test-users`, `rag-live`, `browser-live` through an SSH tunnel on local port 4443. Rollback material on the VM: the previous checkout in `/home/ubuntu/genai-rag-mvp` (untouched, `main` at `a1290b0`), `/home/ubuntu/backups/20261204-1500/rag.dump` (`pg_dump -Fc` taken before the migration) and images tagged `:rollback-20261204`; rolling back needs the dump restored because the old code does not know V21/V22. The release `.env` is a copy of the old one plus a generated `EXTRACTOR_API_TOKEN` (Compose requires it even without the `docling` profile) and two generated test accounts. Preprod runs without `docling`, so PDF/Office/image extraction is unavailable there, as before. At deploy time the VM clock was about 23 hours behind, so `apt-get update` failed in image builds on the VM and the `rag-service` image was built on the Mac for `linux/amd64` and copied with `docker save | ssh docker load`. The clock was corrected afterwards with a one-off `sudo chronyc makestep` (chrony reached its servers but only slews after its first three updates); a build on the VM has not been retried since.
- **Local ports (2026-12-04):** `compose.yaml` publishes Traefik on `RAG_HTTP_PORT`/`RAG_HTTPS_PORT` (defaults 80/443, used by preprod). `dev_test_2` and `dev_test` set 4080/4443, `RAG_APP_URL=https://app.localhost:4443` and `KEYCLOAK_PUBLIC_URL=https://auth.localhost:4443` in their env files (examples and the ignored local files). The Keycloak client allows the `:4443` redirect, origin and logout URLs in `rag-realm.json` and `admin-init.sh`. Live-suite scripts take the URL from `RAG_APP_URL`.
- **Keycloak test accounts (2026-12-04):** `admin-init.sh` creates optional `KEYCLOAK_TEST_USER_1_*`/`_2_*` accounts (non-admin). They exist on `dev_test_2` and preprod as `test-user-1` and `test-user-2`; the suite `test-users` checks them. Observed: no account holds the Keycloak realm role `USER` (the realm file's default-role composite is not in effect); the app grants `ROLE_USER` to every signed-in account itself, so behaviour is unaffected.
- **SonarQube (2026-12-04):** `compose.sonarqube.yaml` plus `scripts/quality/sonarqube-up.sh` and `sonar-scan.sh`; `sonar-maven-plugin` is pinned in the root `pom.xml`. First analysis: both quality gates OK. Java: 9,467 lines, 69.2 % coverage, 0.5 % duplication, 27 open issues, of which 14 are "multiple beans match" on provider beans that are conditional on `rag.provider` and 2 are security review points in `SecurityConfiguration` (CSRF skipped for bearer requests; CSRF cookie readable by script), both intended. Frontend: 4,581 lines, 11 open issues, one asking to verify the sender of the service-worker message. Nothing was changed in response to the findings.
- **Image builds (2026-12-04):** the Dockerfile build stages install `unzip`. Without it the Maven wrapper downloads the `.tar.gz` distribution and its checksum check (which is for the `.zip`) fails; this only showed after the build cache was pruned. Docker Desktop memory is 12 GB.
- **Keycloak production mode on preprod (2026-12-04):** `compose.preprod_test.yaml` starts Keycloak with `start --import-realm` and its own PostgreSQL (`keycloak-db`, volume `keycloak-db-data`, password `KEYCLOAK_DB_PASSWORD` in `.env.preprod_test`); TLS still ends at Traefik. Local stacks keep `start-dev`. The preprod realm was moved with `kc.sh export --realm rag --users realm_file` from the stopped development instance and `kc.sh import` into PostgreSQL before the first production start, so the three accounts kept their IDs (the export run needs 2 GB; with the base 1 GB limit it is OOM-killed). The old file store is still in the `keycloak-data` volume and the export (with password hashes) is in `/home/ubuntu/backups/20261204-1500/keycloak-rag-realm-export.json`. Afterwards the preprod smoke, `test-users`, `rag-live` and `browser-live` passed. Still as before: hostname `auth.localhost`, self-registration enabled, reachable only through an SSH tunnel.
- **GitHub sign-in (2026-12-04):** `admin-init.sh` creates or updates a Keycloak identity provider `github` when `KEYCLOAK_GITHUB_CLIENT_ID` and `KEYCLOAK_GITHUB_CLIENT_SECRET` are set (one GitHub OAuth app per environment; callback `<KEYCLOAK_PUBLIC_URL>/realms/rag/broker/github/endpoint`). It is configured on `dev_test_2`; the suite `github-login` confirms the login page offers GitHub and hands over with the configured client ID and callback. A complete sign-in with a real GitHub account has not been tested. Any GitHub account can sign in and gets a personal workspace without admin rights. Preprod was then configured too and `github-login` passes there through the tunnel, but it was given the same OAuth app (client ID) as `dev_test_2`; the callback URLs differ in port (4443 locally, 443 on preprod), so a real sign-in can complete on only one of them until preprod gets its own app.
- LangSmith is an optional alternate OTLP destination using `compose.langsmith.yaml` and the `langsmith` Spring profile. It is not enabled by default, and its overlay must not be combined with `compose.langfuse.yaml`. No LangSmith credentials are committed or required by CI.
- The authenticated preprod smoke made bounded live Infomaniak calls and
  cleaned up its synthetic records. PR #5 has since been merged to `main`;
  earlier local-only notes in this handoff are historical, not current VCS state.
- Local deployment verification (2026-11-25): the Compose app and Keycloak are running on loopback; V7 is applied to the local database. 69 Maven tests passed, and live OIDC login, admin-role mapping, workspace access, CSRF, workspace isolation, and logout passed. No Infomaniak inference was triggered. The existing VM was not changed.

## Open work

1. Configure Infomaniak product ID, API token, available chat/embedding model IDs and matching vector dimension in a local `.env`; do not commit secrets.
2. Before deploying Keycloak, choose public issuer/redirect URLs, configure TLS and a trusted reverse proxy, and replace local bootstrap credentials. Compose currently provides development-mode Keycloak only.
3. Configure backups for the PostgreSQL and RustFS volumes.
4. Commit or push only when explicitly requested.

## Resume

Open this project in IntelliJ, then start a new Copilot Chat session and ask it to read this `HANDOFF.md` and `README.md`. The active Copilot conversation is not automatically transferred into a different IDE window.
