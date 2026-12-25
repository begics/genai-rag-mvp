# Architecture

Registered evaluations use isolated per-dataset workspaces. The RAG service
tracks their ownership and run heartbeats in PostgreSQL. Expired work fails
without automatically replaying provider requests. V43 also adds an object
deletion queue: database changes commit before upload removal, and terminal
new uploads reserve their random physical keys in the queue before PUT.
Registration clears the reservation in the same transaction. Cleanup skips
locked rows and registered uploads. V44 derives both staged keys from the
workspace and job IDs on terminal transitions or deletion of unfinished jobs.
Staging locks the current job during PUT; retryable jobs retain their artifacts.

## Current architecture diagram and business use cases

The [current component diagram](architecture-current.puml) is PlantUML source
for the topology in this working tree. It shows the three RAG stages and
indexing worker inside `rag-service`; the extractor is a separate, optional
private service. The [business use cases](business-use-cases.md) describe the
user outcomes, workflows, and limitations.

A running environment may differ from this source; see [HANDOFF.md](../HANDOFF.md)
for the recorded deployment state.

## Deployment-fixed model roles

Production model execution uses Infomaniak AI Services. The deployment configures
fixed assignments for answer generation, agent planning, embeddings, reranking,
screening, grounding, and transcription; query requests and
the client UI do not select a provider or model. The offline provider is retained
only for tests and demos. No production model catalog or external answer-provider
override is exposed.

Completed query responses include optional typed execution metadata for the
configured answer, planner, and grounding model IDs and whether the answer cache
was hit. The assistant displays returned IDs beside the answer for provenance.
Cached responses preserve the configured model identity of the generation that
created them; legacy cache entries disclose the cache hit without guessing a
model ID. Usage attribution and diagnostics use the same deployment assignments.

## Current state: four Spring services, one Python evaluation service, seven Maven modules

The Maven reactor contains seven application/shared modules and one standalone
evaluation module: `rag-services/shared-libs-and-api`,
`rag-services/shared-spring-common`, `rag-services/shared-docling-client`, `rag-services/rag-service`,
`rag-services/security-service`, `rag-services/quality-agent`,
`rag-services/extractor-service`, and
`tests/rag-evaluation`. `security-service` is the private browser/API
security BFF and is the Compose OIDC, session, CSRF and logout boundary. The
`shared-libs-and-api` module holds shared
transport DTOs, pure domain types, and service ports. `shared-spring-common`
contains reusable Spring HTTP, security, observability, and workspace
components. `shared-docling-client` holds the single Docling HTTP client
(`DoclingDocumentParser`), registered by Spring Boot auto-configuration and
used by `extractor-service`. `rag-service` is the main Spring Boot application. `extractor-service` is a
required, private, standalone Spring Boot service that reads an object from RustFS,
converts it with Docling, and writes `extracted/<key>.md` back to RustFS
(bearer-token protected, no published port; `rag-service` delegates PDF, Office and image
conversion to it after its own malware scan; there is no in-process parsing fallback and the extractor does not run ClamAV). The evaluation
module is test tooling, not a deployed service. `ragas-service` is an optional
Python evaluation service with no public port; authenticated Operations APIs in
`rag-service` submit prepared RAGAS records and read persisted job status.
The former `file-service` was
merged into `rag-service` (Phase 4A), which removes the private
service-to-service hop and its shared token:

```text
platform-core/: shared infrastructure configuration and assets
rag-services/
  shared-libs-and-api: shared DTOs, domain types, and ports
  shared-spring-common: shared Spring HTTP/security/observability/workspace components
  shared-docling-client: shared Docling HTTP client (auto-configured)
  security-service: OIDC / browser session / CSRF / bearer validation / token relay
  rag-service: private OAuth resource server
     -> 1 Data Preparation (load -> scan -> extract -> review -> chunk -> embed -> store)
     -> 2 Retrieval (query prep -> embed -> hybrid search -> dedup -> rerank)
     -> 3 Generation / agent (augment -> LLM -> grounding -> answer + sources)
  extractor-service: private RustFS object -> Docling -> Markdown (optionally extracted/<key>.md)
     <- required by rag-service after its malware scan
  ragas-service: private persistent Infomaniak RAGAS evaluation jobs
     <- called only through rag-service Operations APIs
tests/
  rag-evaluation: standalone JUnit and Playwright evaluation suites
```

Operations evaluation runs use immutable packaged corpora/manifests in the
`rag-service` image. `rag-service` creates a temporary owner workspace, uploads
and indexes registered documents, auto-approves only those operator-selected
evaluation fixtures, records actual answers and retrieved passages, submits
RAGAS records to `ragas-service`, and deletes temporary upload/index state.
Golden datasets run through the same live collector but are reported as
deterministic required-value/abstention checks rather than flattened into the
RAGAS mean. Run metadata, generated records, sanitized events and combined
reports persist in the RAG database; provider credentials remain deployment
secrets.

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
    (`DocumentContentService` and the `RagDocumentAccessService` adapter
    behind the `FileWorkflowDocumentAccess` port).
  - Plus independent resource-token validation, workspace authorization, model providers, the shared
    two-level query/answer `cache` package, and the Flyway-managed schema. `EmbeddingModel` and
    `Reranker` stay in `model` because Data Preparation and Retrieval both use
    embeddings.
  - ArchUnit enforces the stage direction: `preparation` must not depend on
    `api`, `security`, `retrieval`, or `generation`; `retrieval` must not
    depend on `preparation` or `generation`; `generation` must not depend on
    `preparation`. No stage may depend on `improvement` or `document`, and
    those two feature packages depend neither on each other nor on a stage. `/api/pipeline-info` returns a `stages` list that groups the
    active components by stage and package for the UI.
- `security-service` integrates with Keycloak and owns authorization-code login
  with PKCE, the browser session, CSRF, logout, coarse API/page route checks,
  and access-token relay. External bearer requests are validated separately.
  It forwards no trusted identity headers and has no application data access.
- `frontend-service` serves the interface (Ask, Library, Admin, How it works) and proxies to the backend. Nginx checks
  Ask and Library HTML with an internal subrequest to `security-service` `/security/me` and restricted pages with
  `/security/page-access`,
  and fails closed
  if the backend is unavailable.
  They reverse-proxy same-origin API and OIDC routes to `security-service`,
  which owns browser authentication. `rag-service` independently validates the
  relayed token and remains responsible for workspace-scoped authorization.
  This keeps browser cookies and CSRF behavior same-origin while workspace
  data authorization stays at the data boundary. Static UI assets
  and offline/sign-in failure notices can load before sign-in.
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

## Features by component

Where each capability lives in `rag-service` (packages under `com.begics.rag`), its endpoint and its switches.

| Capability | Code | Endpoint | Configuration |
|---|---|---|---|
| Corrective retrieval: check the passages, rewrite and search once more | `retrieval.CorrectiveRetriever` | part of `/api/query` | `rag.corrective.*` |
| Grounding check and one stricter retry | `generation.GroundedGenerator`, `GroundingVerifier` | part of `/api/query` | `rag.generation.grounding-retry` |
| Difficulty router: FAST, BALANCED or DEEP per question when none is requested | `retrieval.DifficultyRouter` | part of `/api/query` and `/api/agent/query` (response `preset`) | `rag.router.*`, on in Compose; the Ask page sends `auto` unless a depth is chosen |
| Catalog search over 31 public catalogs and one webpage, automatic routing including "RAG and IR research" | `catalog.CatalogSearchService`, `CatalogRoute`, one connector per source | `POST /api/catalog/search/stream` | `rag.catalog.*`, on in Compose |
| Paper and open-text import (arXiv, DOI, Gutenberg, Internet Archive, ClinicalTrials.gov, openFDA, EUR-Lex, Fedlex) | `preparation.scholarly.ScholarlyImportService`, `OpenTextSources` | `POST /api/uploads/arxiv`, `/doi`, `/catalog-text` | `rag.scholarly-import.*` |
| Passage search in the Library | `service.WorkspaceSearchService` | `POST /api/search` | – |
| MCP server for AI agents | `api.McpController` | `POST /api/mcp` (JSON-RPC 2.0) | – |
| Hash-chained audit trail, without content | `audit.AuditTrail`, `AuditFilter` (`V51`) | `GET /api/ops/audit` | – |
| Operating mode (warn, read-only, suspended) | `operating.OperatingModeFilter`, `OperatingModeStore` (`V52`) | Admin page | – |
| Erasure on delete across index, diagnostics, caches and storage | `preparation.StorageQuotaService` | `DELETE /api/uploads` | see [erasure](erasure-and-audit.md) |
| Provider limits: bounded concurrency; 429, 5xx, I/O failures and timeouts answered as a retryable 503 | `model.ProviderCallLimiter` | all model calls | `rag.provider-limits.*` |
| Paid evaluation ablation arms A0–A4, H, R, D | `service.EvaluationAblation` | `/api/pipeline-info` reports the arm | `rag.evaluation.ablation.*`, evaluation deployments only |

`rag-quality-agent` (module `rag-services/quality-agent`) samples answers for continuous quality checks, and the
optional `ragas-service` (Compose profile `ragas`) runs RAGAS evaluations for the Admin page; Portainer is bound to
`127.0.0.1:9443` for local container inspection.

## Trust boundary and pipeline

`security-service` is the application's OIDC and browser-security boundary;
`rag-service` is the resource and workspace-authorization boundary;
Traefik routes traffic but does not enforce a separate sign-in session. Every
query, agent, feedback, self-improvement, and file call resolves the
authenticated user's workspace in-process; the gateway relays the user's
audience-scoped access token and there is no internal service-token route.
Only private platform services can reach `rag-service`, and it publishes no
host port. Static assets are public, but
application HTML and API operations require authentication. The custom
Keycloak protocol mapper emits a signed authentication-origin claim.
`security-service` and `rag-service` grant full access only to local `ADMIN`
tokens; brokered
sessions, including linked administrators, and local non-admin sessions can
can use the Assistant and its explicitly allowed workspace-scoped APIs, but
cannot access Files, Operations, or administrative APIs. Missing origin claims
fail closed for full access. Restart `security-service` when invalidating
current in-memory browser sessions; `rag-service` replicas do not hold them.
`security-service` admits GitHub-brokered logins only for active members of the
configured organization and re-checks membership at most every 15 minutes,
ending the session on removal (fail closed). Already issued access tokens live
until they expire.

`IndexingJobWorker` depends on the shared `IndexingTarget` contract, which
`LocalDocumentIndexer` implements. The worker reads, scans, parses, screens,
and waits for review. The extracted text is staged in RustFS under a
workspace/job key; the PostgreSQL job row keeps only its `content_ref`. When
extraction is delegated to `extractor-service`, that service also persists the
converted Markdown at `extracted/<original-key>.md`; `rag-service` rejects a
successful response that does not confirm that output key. After
owner approval, the approved text is chunked, an ordered chunk artifact is
written to RustFS, and its reference is stored in `chunks_ref`.
Chunking first preserves Markdown section boundaries at the highest heading
level that fits: it uses a lower heading level only when a parent section
exceeds the configured token limit, then falls back to overlapping token
splits within an oversized leaf section. Heading-like text inside fenced code
blocks is not treated as a section boundary.
Optional provider-backed `ChunkEnricher` runs only after owner approval. It
performs a generation pass and one or two verification passes over each target chunk plus
bounded adjacent chunk context, producing supported question/answer text for
search enrichment. The original passage remains the cited/generated context;
enrichment is stored separately in `chunks.search_content` and participates
in the chunk embedding, full-text index, and reranker input, but is not sent as
generation evidence. The feature is disabled by
default and bounded per document by `RAG_ENRICHMENT_MAX_CHUNKS`.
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
Uploads accept up to 50 files per batch, 50 MiB per file, 250 MiB total, and
2.5 million extracted characters per document. Screening uses overlapping
100,000-character requests. Jobs remain in the `CHUNKING` stage until embedding and
storage complete.
Existing indexed chunks remain searchable, but oversized stored originals cannot
be reprocessed through the shared reader.
Existing staged artifacts retain their prior read ceiling for in-flight jobs.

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
`rag-service` implements it with its document store.

## Repository and deployment topology

The root `compose.yaml` is the canonical full-stack Compose definition. It
references shared configuration and assets under `platform-core/` and service
Dockerfiles under `rag-services/`; environment-specific Compose overlays remain
at the repository root. This avoids maintaining duplicate platform service
definitions that can drift from the full stack.

- **Local / dev**: Docker Compose, with Traefik routing loopback app traffic to
  `frontend-service`; it serves the UI and proxies API/OIDC requests to
  `security-service`, which relays them to `rag-service`. Public ingress is not part of the maintained Compose stack.
  No host-published RAG port is configured. PostgreSQL/pgvector, RustFS,
  ClamAV, Docling, Redis, Keycloak, and model providers remain shared
  dependencies. The maintained local test environment is `dev_test_2`
  (Infomaniak for every model call, no local model;
  `scripts/local-development/deploy-dev-test-2.sh`). Published Compose ports
  stay bound to loopback. The maintained SSH-only Infomaniak Cloud integration
  environment uses `compose.integration_test.yaml`, the
  `genai-rag-mvp-integration` Compose project, and Keycloak production mode.
  It uses the same loopback ports as `dev_test_2`; access is provided only
  through SSH port 22 forwarding.
- **Code quality**: an optional local SonarQube server (`compose.sonarqube.yaml`, separate Compose
  project, loopback port 19000) analyses the Java modules through Maven and the frontend through a
  scanner container. It is not part of the application stacks or CI.
- **External deployments**: `integration_test` is the maintained private
  integration target. Deployment configuration and authorization for any other
  environment must be supplied and reviewed by the operator; do not change infrastructure
  without explicit authorization.

Docker Compose is the maintained runtime definition. No Kubernetes deployment
manifests are maintained in this repository.
