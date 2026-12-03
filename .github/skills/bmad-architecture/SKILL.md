---
name: bmad-architecture
description: Assess or document technical architecture decisions for this Spring Boot RAG project. Use when asked for architecture, solution design, component boundaries, data flow, deployment, technical tradeoffs, or a significant cross-cutting decision.
---

# Architecture decisions

Read the affected module READMEs, `README.md`, `HANDOFF.md`, `compose.yaml`, and
code before proposing changes. Describe the current design first.

Current topology (verify before relying on it):

- `rag-services/file-service` — public API behind the frontend: uploads,
  scanning, parsing, review, chunking, and indexing-job orchestration.
- `rag-services/rag-service` — private; retrieval, generation, agents,
  embeddings, the chunk store, and the existing Flyway migrations.
- `rag-services/document-store-service` — private JWT resource server (port
  8081): lists/reads/deletes workspace documents and administers workspaces and
  members; reads the shared schema but never migrates it and does not create
  documents. Not yet routed by the frontend or Traefik.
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
