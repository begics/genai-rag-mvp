# Architecture

## Current state: three services, six Maven modules

The Maven reactor contains five application/shared modules and one standalone
evaluation module: `rag-services/shared-libs-and-api`,
`rag-services/shared-spring-common`, `rag-services/document-store-service`,
`rag-services/file-service`, `rag-services/rag-service`, and
`tests/rag-evaluation`. The
`shared-libs-and-api` module holds shared transport DTOs, pure domain types,
and service ports. `shared-spring-common` contains reusable Spring HTTP,
security, observability, and workspace components. The three Spring Boot
applications are independently packaged and deployed; the evaluation module
is test tooling, not a deployed service:

```text
platform-core/: shared infrastructure configuration and assets
rag-services/
  shared-libs-and-api: shared DTOs, domain types, and ports
  shared-spring-common: shared Spring HTTP/security/observability/workspace components
  document-store-service: JWT API -> workspace access -> document/workspace stores
  file-service: browser/API edge -> ingestion workflow -> private RAG clients
  rag-service:  private APIs -> retrieval / answer / agent -> chunk store + models
                           ^                         |
                           +---- file comparison ----+
tests/
  rag-evaluation: standalone JUnit and Playwright evaluation suites
```

- `file-service` owns upload/document/workspace APIs, malware scanning,
  extraction/transcription, screening and review, quota checks,
  indexing-job state and recovery, approved-text chunking, temporary chunk
  artifacts, OIDC login, and workspace authorization.
- `rag-service` owns query/retrieval/answering, agent planning, feedback and
  self-improvement, embedding and re-embedding, and the
  document/chunk store.
- `document-store-service` is a stateless JWT resource server (private port
  8081, no published host port). It lists, reads, and deletes workspace
  documents and administers workspaces and members under `/api/documents` and
  `/api/workspaces`, authorizing every request through the shared
  `WorkspaceAccessService`. It does not create documents and runs no
  migrations; it is not yet routed by the frontend or Traefik.
- `frontend-service` serves the static Assistant, Files, and public demo pages.
  It reverse-proxies same-origin API and OIDC routes to `file-service`, which
  remains responsible for sessions, authentication, and workspace-scoped
  authorization. This keeps browser cookies and CSRF behavior same-origin
  without moving application security into the static server.
- All services initially share PostgreSQL. `rag-service` is the only Flyway
  migration owner; RustFS remains the shared original-object store.

## Service communication and trust boundary

The file-service is the OIDC and workspace-authorization edge. It proxies
query, agent, feedback, and self-improvement calls to private RAG endpoints
after resolving the authenticated user's workspace. Service-to-service calls
use the shared `RAG_INTERNAL_SERVICE_TOKEN`; this authenticates the calling
service, not an end user, and does not replace workspace authorization at the
edge. Keep RAG's `/internal/**` routes off public ingress and the host network.

`IndexingJobWorker` depends on the shared `IndexingTarget` contract rather than
`RagService`. It reads, scans, parses, screens, and waits for review in
file-service. The extracted text is staged in RustFS under a workspace/job key;
the PostgreSQL job row keeps only its `content_ref`. After owner approval,
file-service chunks the approved text, writes an ordered chunk artifact to
RustFS, and stores its reference in `chunks_ref`. It posts only the source,
workspace ID, and job ID to the private indexing API. RAG retrieves the chunk
artifact through a token-protected file-service endpoint that releases chunks
only for an approved, active job, then embeds and persists them. The artifact
contains workspace/job identity and chunk sequence numbers, with optional
page/time fields for extractors that provide structured locations. Current
extractors return text without those structured anchors. Both temporary artifacts remain
available across bounded retries and are deleted after completion or terminal
failure. This keeps document text and chunks out of the indexing request and
job table.
Uploads accept up to 100 files per batch, 100 MiB per file, 500 MiB total, and
5 million extracted characters per document. Screening uses overlapping
100,000-character requests. The file-service always uses the private HTTP
adapter in Compose. Remote jobs remain in the file-side `CHUNKING` stage until
the indexing request completes because no progress-event contract exists yet.

This follows Microsoft's logical separation of a document data pipeline from
the query-serving/orchestration flow; it does not require each pipeline stage
to be a separate microservice. The agent plans searches and invokes retrieval
through the RAG query path; it can issue multiple planned searches before
forming an answer. Keep retrieval available as a bounded tool operation rather
than giving the agent direct database access. Standard RAG remains the simpler
path for questions resolved by one search.

File-side services depend on the `FileWorkflowDocumentAccess` contract for
document listing, source-chunk reads, deletion, and indexed-usage accounting.
RAG implements that contract through its document store. The agent's
exact-paragraph comparison calls back from rag-service to file-service over
the same token-protected private network. This preserves file-service
ownership of original-object reads, but introduces a runtime dependency in
both directions for that agent feature; a future contract could remove the
cycle. This trust model does not protect against a compromised trusted service.

Both services initially use the same database because file workflows still
depend on shared workspace, job, upload-metadata, and document state. This is
not an independent-database boundary; keep the services in one coordinated
release until direct database coupling is removed. Remote progress reporting
and partial-failure semantics also need a defined contract.

## Repository and deployment topology

The root `compose.yaml` is the canonical full-stack Compose definition. It
references shared configuration and assets under `platform-core/` and service
Dockerfiles under `rag-services/`; environment-specific Compose overlays remain
at the repository root. This avoids maintaining duplicate platform service
definitions that can drift from the full stack.

- **Local / dev**: Docker Compose, with Traefik routing loopback app traffic to
  `frontend-service`; it serves the UI and proxies API/OIDC requests to
  `file-service`. Public ingress is not part of the maintained Compose stack.
  No host-published RAG port is configured. PostgreSQL/pgvector, RustFS,
  ClamAV, Docling, Redis, Keycloak, and model providers remain shared
  dependencies. Published Compose ports stay bound to loopback.
- **VM / pre-prod**: coordinated deployment of both images against the shared
  database and object store. Do not deploy or change firewall settings without
  explicit authorization.

Docker Compose is the maintained runtime definition. No Kubernetes deployment
manifests are maintained in this repository.
