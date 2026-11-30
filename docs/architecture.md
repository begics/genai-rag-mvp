# Architecture

## Current state: two services, three Maven modules

The Maven reactor contains `contract`, `file-service`, and `rag-service`.
`contract` holds shared transport DTOs, pure domain types, and service ports.
The two Spring Boot applications are independently packaged and deployed:

```text
file-service: browser/API edge -> ingestion workflow -> private RAG clients
rag-service:  private APIs -> retrieval / answer / agent -> chunk store + models
                         ^                         |
                         +---- file comparison ----+
               contract module (DTOs + ports)
```

- `file-service` owns upload/document/workspace APIs, malware scanning,
  extraction/transcription, screening and review, chunking, quota checks,
  indexing-job state and recovery, and the static UI assets.
- `rag-service` owns query/retrieval/answering, agent planning, feedback and
  self-improvement, embedding and re-embedding, and the document/chunk store.
- Both services initially share PostgreSQL. `rag-service` is the only Flyway
  migration owner; RustFS remains the shared original-object store.

## Service communication and trust boundary

The file-service is the OIDC and workspace-authorization edge. It proxies
query, agent, feedback, and self-improvement calls to private RAG endpoints
after resolving the authenticated user's workspace. Service-to-service calls
use the shared `RAG_INTERNAL_SERVICE_TOKEN`; this authenticates the calling
service, not an end user, and does not replace workspace authorization at the
edge. Keep RAG's `/internal/**` routes off public ingress and the host network.

`IndexingJobWorker` depends on the contract `IndexingTarget` rather than
`RagService`. It reads, scans, parses, screens, waits for review, and chunks
approved text in file-service before sending chunks to RAG; `RagService` embeds
and persists them. The file-service always uses the private HTTP adapter in
Compose. Remote jobs remain in the file-side `CHUNKING` stage until the RAG
request returns because no progress-event contract exists yet.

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

## Deployment topology

- **Local / dev**: Docker Compose, with Traefik routing public app traffic to
  file-service and no host-published RAG port. PostgreSQL/pgvector, RustFS,
  ClamAV, Docling, Redis, Keycloak, and model providers remain shared
  dependencies. Published Compose ports stay bound to loopback.
- **VM / pre-prod**: coordinated deployment of both images against the shared
  database and object store. Do not deploy or change firewall settings without
  explicit authorization.
- **Kubernetes**: manifests are preparation artifacts and may not yet reflect
  the two-service topology; treat Compose as the current runtime definition.
