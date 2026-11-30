# Architecture

## Current state: a modular monolith with clean seams

The RAG MVP is a single Spring Boot deployable (`com.begics.rag`) that already
enforces the boundaries a microservice split would need. `ArchitectureTest`
(ArchUnit) verifies the dependency direction at build time:

```
api (controllers)  →  service  →  store / storage (providers)
        ↑                    ↑
   contract (DTOs)      domain (pure types)
        ↑                    ↑
   model (AI adapters)   security / observability (cross-cutting)
```

- `api/` — HTTP surface (Agent, Csrf, Document, Feedback, Home, PipelineInfo,
  Rag, Upload, Workspace controllers).
- `service/` — orchestration and business rules (RagService, AgentService,
  IndexingJobWorker, guardrails, quota, caching).
- `store/` + `storage/` — persistence (JdbcDocumentStore, IndexingJobStore) and
  external providers (S3/RustFS, ClamAV, Docling).
- `model/` — AI provider adapters (Infomaniak, Ollama, LlamaCpp, MLX Whisper,
  reranker, grounding verifier) behind small interfaces.
- `contract/` + `domain/` — DTOs and pure domain types with no framework deps.

## Why not split into microservices now

The product is a single-user / small-team RAG assistant with one deployable and
one database. A full microservice split would add, without a matching payoff:

- distributed transactions across indexing, storage, and vector search;
- duplicated auth (Keycloak OIDC) and workspace-scoped authorization;
- network hops on the hot query path (retrieve → rerank → answer → ground);
- operational cost (service discovery, tracing, per-service deploys).

The pragmatic target is therefore a **modular monolith with extraction seams**:
keep the current boundaries, and extract a service only when a concrete
operational driver appears.

## Extraction seams (candidate future services)

Each seam is already isolated behind an interface and a single package, so
extraction is a packaging/deployment change, not a rewrite.

| Seam | Package | Extract when | Interface |
|------|---------|--------------|-----------|
| Indexing worker | `service/IndexingJobWorker` + `IndexingJobStore` | Indexing throughput or memory (Docling) competes with query latency | `IndexingJobService` |
| Inference providers | `model/*` | Provider-specific scaling, per-provider rate limits, or GPU placement | `EmbeddingModel`, `Reranker`, `GroundingVerifier`, chat lambda |
| Document extraction | `storage/DoclingDocumentParser` | CPU/memory-heavy extraction needs dedicated, horizontally-scaled workers | `DocumentParser` |
| Malware scanning | `storage/ClamAvFileMalwareScanner` | Scanning latency or isolation requirements | `FileMalwareScanner` |
| Agent planner | `service/AgentService` | Multi-step agent reasoning needs its own concurrency/state | `AgentService.query` |

## Extraction rules (when a seam becomes a service)

1. Extract behind the existing interface; do not widen it.
2. Keep workspace-scoped authorization at the edge (API gateway / BFF), not
   duplicated per service.
3. Share the database only where transactional consistency is required
   (indexing job state); otherwise use the S3/RustFS object store as the
   integration point.
4. Preserve the ArchUnit rules; add a rule per extracted module so the
   direction stays enforced.

## Deployment topology

- **Local / dev**: Docker Compose (Traefik → app, Keycloak, Postgres/pgvector,
  RustFS, ClamAV, Docling, Redis, Jaeger, llama-reranker). Loopback-only.
- **VM / pre-prod**: same Compose stack behind UFW (`deploy/ufw/`), with the
  optional Infomaniak provider enabled via `.env`.
- **Kubernetes (optional)**: manifests in `deploy/k8s/` mirror the Compose
  services; use them only if the VM outgrows a single host.
