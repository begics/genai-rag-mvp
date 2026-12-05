# Architecture

## Request-scoped model selection

The authenticated `GET /api/models` catalog exposes only operator-enabled answer
and planner IDs for the configured provider. In the GUI's advanced options, users
can select either role for their next question; direct RAG disables the planner.
`chatModel` is optional on direct and agent query requests, and `plannerModel` is
optional on agent requests, including their streaming endpoints. Omitted values
retain server defaults. Invalid or unlisted IDs fail with HTTP 400 before
retrieval or provider work.

`RagService` passes the answer choice into `generation`; `AgentService` chooses
its planner independently. Immutable provider adapter registries are selected
per request, never by mutating singleton state. Answer cache keys include the
effective answer model, so cached answers cannot cross model choices. Provider
usage attribution retains the selected adapter's actual model ID. Embeddings,
reranking, grounding, screening, invoice extraction, and existing indexes are
not changed by the GUI. No new service, database migration, or inter-service
boundary is introduced.

Completed query responses include optional typed execution metadata for the
effective answer, planner, and grounding model IDs and whether the answer cache
was hit. The assistant displays those returned values beside the answer, so
changing a selector later does not rewrite provenance. Cached answers retain the
model ID of the generation that created them; legacy cache entries disclose the
cache hit without guessing a model ID.

Configure comma-separated additional IDs with `INFOMANIAK_AI_CHAT_MODELS` and
`INFOMANIAK_AI_PLANNER_MODELS`, or `RAG_OLLAMA_CHAT_MODELS` and
`RAG_OLLAMA_PLANNER_MODELS`. Defaults are always included, with at most 16 IDs
per role. Preprod uses the `PREPROD_INFOMANIAK_AI_CHAT_MODELS` and
`PREPROD_INFOMANIAK_AI_PLANNER_MODELS` overrides. Changing operator allowlists
requires restarting the app; choosing an enabled model does not. These lists
are curated, not automatically populated from the provider inventory: an ID
alone does not demonstrate streaming or strict JSON-schema compatibility.
Verify both protocols on preprod with synthetic inputs before enabling a model
for the corresponding role. Model availability and pricing remain provider
dependent.

An optional stronger answer model can run on any OpenAI-compatible https endpoint
through the same Spring AI client: set `RAG_EXTERNAL_ANSWER_BASE_URL`,
`RAG_EXTERNAL_ANSWER_API_KEY` and `RAG_EXTERNAL_ANSWER_MODEL` together (preprod:
the `PREPROD_` variants). It becomes the default answer model as
`external/<model>`; Infomaniak answer models stay selectable per request. It only
answers: embeddings, reranking, planning, screening and grounding checks stay on
Infomaniak. Questions and retrieved passages are sent there after the same
limited masking, and its calls have no CHF price, so they count as unpriced in
cost-per-query reports. GitHub Copilot offers no supported endpoint for this:
GitHub Models' inference API was retired on 30 July 2026.

## Current state: two Spring services, six Maven modules

The Maven reactor contains five application/shared modules and one standalone
evaluation module: `rag-services/shared-libs-and-api`,
`rag-services/shared-spring-common`, `rag-services/shared-docling-client`, `rag-services/rag-service`,
`rag-services/extractor-service`, and `tests/rag-evaluation`. The `shared-libs-and-api` module holds shared
transport DTOs, pure domain types, and service ports. `shared-spring-common`
contains reusable Spring HTTP, security, observability, and workspace
components. `shared-docling-client` holds the single Docling HTTP client
(`DoclingDocumentParser`), registered by Spring Boot auto-configuration and
used by both services. `rag-service` is the main Spring Boot application. `extractor-service` is a
small, private, standalone Spring Boot service that reads an object from RustFS,
converts it with Docling, and writes `extracted/<key>.md` back to RustFS
(bearer-token protected, no published port; `rag-service` delegates PDF, Office and image
conversion to it after its own malware scan when `EXTRACTOR_BASE_URL` is set, otherwise it calls Docling directly;
no ClamAV scan). The evaluation
module is test tooling, not a deployed service. The former `file-service` was
merged into `rag-service` (Phase 4A), which removes the private
service-to-service hop and its shared token:

```text
platform-core/: shared infrastructure configuration and assets
rag-services/
  shared-libs-and-api: shared DTOs, domain types, and ports
  shared-spring-common: shared Spring HTTP/security/observability/workspace components
  shared-docling-client: shared Docling HTTP client (auto-configured)
  rag-service: browser/API edge
     -> 1 Data Preparation (load -> scan -> extract -> review -> chunk -> embed -> store)
     -> 2 Retrieval (query prep -> embed -> hybrid search -> dedup -> rerank)
     -> 3 Generation / agent (augment -> LLM -> grounding -> answer + sources)
  extractor-service: private RustFS object -> Docling -> Markdown (optionally extracted/<key>.md)
     <- called by rag-service after its malware scan when EXTRACTOR_BASE_URL is set
tests/
  rag-evaluation: standalone JUnit and Playwright evaluation suites
```

- `rag-service` owns all three stages (after Hamza Abbas, "RAG from scratch"):
  - **Data Preparation** (`preparation` package: `DocumentUploadService`,
    `IndexingJobService`/`IndexingJobWorker`/`IndexingJobRecovery`,
    `TextChunker`, `StorageQuotaService`, `LocalDocumentIndexer`):
    upload/document/workspace APIs, malware scanning,
    extraction/transcription, screening and review, quota checks,
    indexing-job state and lease-based recovery (`IndexingLeaseKeeper`),
    approved-text chunking, temporary chunk
    artifacts, in-process embedding, re-embedding, and writing
    documents/chunks/vectors to pgvector. Docling parsing and malware scanners
    stay in `storage` as infrastructure adapters.
  - **Retrieval** (`retrieval` package: `Retriever` / `HybridRetriever` with
    query preparation, cached embeddings, hybrid search with metadata filters
    via the `ChunkSearch` port, dedup, and rerank). Multiple planned queries
    (at most three) are searched concurrently on virtual threads with the
    trace context propagated; results keep query order.
  - **Generation** (`generation` package: `Generator` / `GroundedGenerator`
    with context augmentation, LLM call, grounding check, answer cache, and
    sources; `AssistantPrompt` builds mode/self-improvement instructions; the
    generation-owned `ChatModel` and `GroundingVerifier` ports are implemented
    by `model` adapters). `RagService` is a thin Retrieval → Generation
    orchestrator that rejects unsupported modes before retrieval. Direct and
    agent queries share an internal result that distinguishes no evidence,
    failed grounding, a fresh answer, and a cache hit. Agent steps and traces
    use that outcome rather than inspect the answer text. The public response
    shapes are unchanged.
  - Outside the stages, application code is grouped by feature: `service`
    (`RagService`, `AgentService`, `RequestGuardrails`, `PipelineInfoService`)
    orchestrates queries and agent runs; `improvement` holds answer feedback
    and the self-improvement loop (`SelfImprovementService`,
    `FailureModeClassifier`, `KnowledgeGapDetector`, `RetrievalTuner`,
    `PromptVersionService`). `JdbcImprovementStore` caches each workspace's
    retrieval config and active prompt in memory
    (`rag.improvement.settings-cache-ttl`, default 30s). Local writes evict
    the entry immediately and again when the transaction completes, so other
    replicas see changes within the TTL. `document` holds read-side document features
    (`DocumentContentService`, `DocumentCompareService`,
    `InvoiceExtractionService`, and the `RagDocumentAccessService` adapter
    behind the `FileWorkflowDocumentAccess` port).
  - Plus OIDC login, workspace authorization, model providers, the shared
    two-level query/answer `cache` package, and the Flyway-managed schema. `EmbeddingModel` and
    `Reranker` stay in `model` because Data Preparation and Retrieval both use
    embeddings.
  - ArchUnit enforces the stage direction: `preparation` must not depend on
    `api`, `security`, `retrieval`, or `generation`; `retrieval` must not
    depend on `preparation` or `generation`; `generation` must not depend on
    `preparation`. No stage may depend on `improvement` or `document`, and
    those two feature packages depend neither on each other nor on a stage. `/api/pipeline-info` returns a `stages` list that groups the
    active components by stage and package for the UI and demo.
- `frontend-service` serves the static Assistant, Files, and public demo pages.
  It reverse-proxies same-origin API and OIDC routes to `rag-service`, which
  is responsible for sessions, authentication, and workspace-scoped
  authorization. This keeps browser cookies and CSRF behavior same-origin
  without moving application security into the static server.
- PostgreSQL/pgvector is owned by `rag-service` (sole Flyway migration owner);
  RustFS remains the original-object and staging store.

The workspace-authorized `/api/ops/metrics` endpoint aggregates feedback and
query execution measurements in `rag-service`. Flyway V29 stores the
workspace, completion time, elapsed duration and completion flag; V31 adds an
optional diagnostic identifier for generation failures and other measured queries.
Only successfully persisted diagnostics are linked; the signal API checks both
workspace and the diagnostic's seven-day retention window. An hourly
cleanup removes rows older than 90 days. Measurements start when enabled,
exclude failures before controller execution and may be incomplete on database
errors. Completion includes refusals and cached answers, and is not uptime.
Provider costs are not attributed to individual queries or workspaces.
Flyway V30 adds workspace incident notes. The Ops API resolves workspace
membership for reads and writes, checks signal association within the workspace,
and keeps user-entered notes when source measurements or feedback are removed.
Browser writes use the existing CSRF protection. The debrief stage is explicitly
selected by a user, not inferred from missing diagnostics; no fix is applied
automatically. Notes are visible to workspace members and persist with the workspace.

## Trust boundary and pipeline

`rag-service` is the OIDC and workspace-authorization edge. Every query,
agent, feedback, self-improvement, and file call resolves the authenticated
user's workspace in-process; there is no service-to-service token and no
`/internal/**` route. Only `frontend-service` may reach `rag-service`, and
it publishes no host port.

`IndexingJobWorker` depends on the shared `IndexingTarget` contract, which
`LocalDocumentIndexer` implements. The worker reads, scans, parses, screens,
and waits for review. The extracted text is staged in RustFS under a
workspace/job key; the PostgreSQL job row keeps only its `content_ref`. After
owner approval, the approved text is chunked, an ordered chunk artifact is
written to RustFS, and its reference is stored in `chunks_ref`.
`LocalDocumentIndexer` reads that artifact, embeds the chunks in-process in
batches of at most 100 texts with the configured embedding model (the same
model used for query embeddings), and `IndexedChunkStore` replaces the
document's chunks and vectors in one transaction under a workspace-owner
advisory lock that enforces the storage quota. The artifact contains
workspace/job identity and chunk sequence numbers, with optional page/time
fields for extractors that provide structured locations. Docling returns optional
PDF page, PPTX slide and detected picture/table counts plus conservative PDF text-to-page
spans through the private extractor response; the scanned object is pinned by ETag.
Slide counts require a contiguous converter page map and are not PDF page counts.
Spans refer to UTF-16 offsets in the exact Markdown and are bound to its SHA-256
hash. Only uniquely matched structured text with valid non-conflicting page
provenance is mapped. Counts, spans and hash are staged on the
lease-fenced job across review. The approved chunk artifact contains the counts
and statistics computed once from the complete approved extracted text, before
chunking. The index transaction stores these counts with the document, and the
workspace-scoped `/api/documents/{id}/statistics` endpoint exposes them.
For retrieved documents, generation loads the statistics in a single
workspace-scoped query, identifies the document in its context, and returns
the same optional statistics with source references. The answer cache key
includes the resulting context so replacing document statistics cannot reuse a
stale answer. Retrieval can miss a requested document and model grounding is
not a guarantee; source disclosures distinguish unknown values from zero.
For matching approved text, chunking preserves only unambiguous single-page
locations; unmapped, repeated, changed or multi-page passages remain unknown.
Fully mapped page blocks are chunked separately with overlap within a page, not
across page boundaries, so cross-page retrieval context may be reduced.
The chunk artifact and indexed chunks carry nullable page numbers, not the
temporary spans or hash. Retrieval, reranking, source references and the answer
cache preserve the page number. Page references depend on Docling and OCR and
are not independently verified. Legacy artifacts have unknown counts and
locations. Both temporary artifacts remain
available across bounded retries and are deleted after completion or terminal
failure. This keeps document text and chunks out of the job table.
Uploads accept up to 100 files per batch, 100 MiB per file, 500 MiB total, and
5 million extracted characters per document. Screening uses overlapping
100,000-character requests. Jobs remain in the `CHUNKING` stage until embedding and
storage complete.

This follows Microsoft's logical separation of a document data pipeline from
the query-serving/orchestration flow; it does not require each pipeline stage
to be a separate microservice, so the stages are packages inside one
deployable. The agent plans searches and invokes retrieval through the RAG
query path; it can issue multiple planned searches before forming an answer.
Keep retrieval available as a bounded tool operation rather than giving the
agent direct database access. Standard RAG remains the simpler path for
questions resolved by one search.

File workflows depend on the `FileWorkflowDocumentAccess` contract for
document listing, source-chunk reads, deletion, and indexed-usage accounting;
`rag-service` implements it with its document store. The agent's
exact-paragraph comparison reads originals in-process, so the former
bidirectional runtime dependency is gone.

## Repository and deployment topology

The root `compose.yaml` is the canonical full-stack Compose definition. It
references shared configuration and assets under `platform-core/` and service
Dockerfiles under `rag-services/`; environment-specific Compose overlays remain
at the repository root. This avoids maintaining duplicate platform service
definitions that can drift from the full stack.

- **Local / dev**: Docker Compose, with Traefik routing loopback app traffic to
  `frontend-service`; it serves the UI and proxies API/OIDC requests to
  `rag-service`. Public ingress is not part of the maintained Compose stack.
  No host-published RAG port is configured. PostgreSQL/pgvector, RustFS,
  ClamAV, Docling, Redis, Keycloak, and model providers remain shared
  dependencies. The working local environment is `dev_test_2` (Infomaniak for
  every model call, no local model; `scripts/local-development/deploy-dev-test-2.sh`).
  `dev_test` is deactivated; in it, the local models run as containers (profile
  `local-models`: `ollama`, `ollama-init`, `whisper`; profile
  `llama-reranker`: llama.cpp), not on the host OS. Published Compose ports stay bound to loopback.
- **Code quality**: an optional local SonarQube server (`compose.sonarqube.yaml`, separate Compose
  project, loopback port 19000) analyses the Java modules through Maven and the frontend through a
  scanner container. It is not part of the application stacks or CI.
- **VM / pre-prod** (Keycloak runs in production mode there, with its own `keycloak-db` PostgreSQL; local stacks use Keycloak's development mode): deployment of the `rag-service` and `frontend-service` images against the shared
  database and object store. Do not deploy or change firewall settings without
  explicit authorization.

Docker Compose is the maintained runtime definition. No Kubernetes deployment
manifests are maintained in this repository.
