---
name: bmad-architecture
description: Assess or document technical architecture decisions for this Spring Boot RAG project. Use when asked for architecture, solution design, component boundaries, data flow, deployment, technical tradeoffs, or a significant cross-cutting decision.
---

# Architecture decisions

Read the affected module READMEs, `README.md`, `HANDOFF.md`, `compose.yaml`, and
code before proposing changes. Describe the current design first.

Current topology (verify before relying on it):

The pipeline follows three stages: Data Preparation (load → chunk → embed →
store), Retrieval, and Generation.

- `rag-services/file-service` — public API behind the frontend and owner of
  Data Preparation: uploads, scanning, parsing, review, chunking, embedding
  (through rag-service's private `/internal/workflow-models/embed`), and
  writing documents/chunks/vectors to pgvector (`IndexedChunkStore`,
  `LocalDocumentIndexer`).
- `rag-services/rag-service` — private; Retrieval (`retrieval` package:
  `HybridRetriever` = query preparation → embed → hybrid search + metadata
  filter via `ChunkSearch` → dedup → rerank) and Generation (`generation` package: `GroundedGenerator` = context → LLM →
  grounding → answer cache → sources; `AssistantPrompt`; `RagService` only
  orchestrates), agents, the
  embedding model provider, and the existing Flyway migrations (the only
  schema owner, including `documents`/`chunks`).
- `rag-services/shared-libs-and-api` (DTOs, domain types, ports, no Spring) and
  `shared-spring-common` (shared Spring code).
- `frontend-service`, `platform-core` (Keycloak, Traefik, ClamAV, Docling,
  reranker, storage), PostgreSQL/pgvector, RustFS, and Redis via Compose.

Cover service ownership and contracts, synchronous or job-based calls between
services, schema and Flyway ownership in the shared `rag` database, shared
module placement, configuration and secrets, deployment, failure modes, and
test strategy where relevant. Identify failure modes and alternatives.
Prefer the smallest change that fits these
boundaries. Do not add a service, database, or broker without a stated reason.
Compare meaningful alternatives. Do not assume a public endpoint, Infomaniak
credentials, or production readiness. Record an ADR only when requested.

When an architecture change is implemented, update this topology and the other
BMAD skills in the same change using the Architecture sync in `bmad-customize`.
