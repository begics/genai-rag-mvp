---
name: bmad-architecture
description: Assess or document technical architecture decisions for this Spring Boot RAG project. Use when asked for architecture, solution design, component boundaries, data flow, deployment, technical tradeoffs, or a significant cross-cutting decision.
---

# Architecture decisions

Read the affected module READMEs, `README.md`, `HANDOFF.md`, `compose.yaml`, and
code before proposing changes. Describe the current design first.

Current topology (verify before relying on it):

The pipeline follows three stages: Data Preparation (load → heading-aware chunk
→ optional Q/A enrichment → embed → store), Retrieval, and Generation.

- `rag-services/security-service` — the private Spring Cloud Gateway MVC BFF:
  Keycloak OIDC callback, PKCE, server-side browser session, CSRF, logout,
  external bearer validation, coarse route authorization and access-token
  relay. It has no RAG data access and never sends trusted identity headers.
- `rag-services/rag-service` — the private RAG OAuth resource server (former
  `file-service` merged in Phase 4A). It independently validates relayed
  tokens, API roles and workspace ownership. Data Preparation (`preparation` package;
  Docling/scanners stay in `storage`): uploads, scanning, parsing, review,
  lease-fenced indexing jobs (V21 `lease_expires_at`, `IndexingLeaseKeeper`),
  heading-aware chunking, optional bounded two-/three-pass Q/A enrichment with
  adjacent-chunk context, in-process embedding, and writing documents/chunks/vectors to
  pgvector (`IndexedChunkStore`, `LocalDocumentIndexer`). Retrieval
  (`retrieval` package: `HybridRetriever` = query preparation → embed → hybrid
  search + metadata filter via `ChunkSearch`, concurrent per planned query →
  dedup → rerank) and Generation
  (`generation` package: `GroundedGenerator` = workspace-scoped retrieved
  document statistics + passage context → LLM → grounding →
  answer cache → sources; owns the `ChatModel`/`GroundingVerifier` ports and
  the `AssistantPrompt` bean; `RagService` orchestrates and reports typed
  query outcomes internally for agent steps and traces, not in the API; shared
  query/answer cache in `cache`), agents, model providers, and the Flyway
  migrations (sole schema owner). Non-stage application code is grouped by
  feature: `service` (query and agent orchestration), `improvement` (feedback
  and self-improvement loop), `document` (document content).
  ArchUnit forbids backward stage dependencies and stage
  dependencies on `improvement` or `document`; `/api/pipeline-info` exposes the `stages` grouping. No `/internal/**` routes or service token.
- `rag-services/shared-libs-and-api` (DTOs, domain types, ports, no Spring) and
  `shared-spring-common` (shared Spring code); `shared-docling-client`
  (auto-configured `DoclingDocumentParser`, used by both services).
- `rag-services/extractor-service` — small private Spring Boot service
  (required in base Compose): `POST /api/extractions` reads a RustFS object, converts
  it with Docling, optionally writes `extracted/<key>.md`; bearer token
  `EXTRACTOR_API_TOKEN`; no ClamAV scan. When `EXTRACTOR_BASE_URL` is set
  (the maintained `dev_test_2` deploy script sets it), `rag-service` scans the object, then calls it with
  persistence enabled and the scanned ETag instead of calling Docling itself. The
  successful response must confirm `extracted/<key>.md` was stored. The
  response carries Markdown, optional PDF page, PPTX slide, picture and table counts, and
  conservative PDF page spans bound to the exact text hash. Counts and temporary
  provenance cross approval via the job; PPTX slide counts remain distinct from
  PDF pages. The approved artifact contains counts and only unambiguous chunk
  page numbers. Retrieval and source disclosures
  preserve optional PDF page numbers. Converter detections are not guaranteed
  comprehensive graphics counts or independently verified page references.
- `frontend-service` and the parallel `frontend-next-service`, which overlays
  its redesigned assets on shared frontend assets; `platform-core` (Keycloak, Traefik, ClamAV, Docling,
  reranker, storage), PostgreSQL/pgvector, RustFS, and Redis via Compose.
  The frontend checks Assistant HTML via `/api/me` and restricted pages via
  `/api/page-access` through `security-service`; coarse authorization is
  checked there and independently in `rag-service`, which owns workspace
  authorization. Only local administrators receive full access using the
  custom Keycloak origin claim;
  brokered and non-admin sessions can use Assistant and workspace-scoped APIs.
  The working local environment is `dev_test_2` (Infomaniak only, deployed with
  `scripts/local-development/deploy-dev-test-2.sh`); it uses Keycloak's local
  development mode and has no local model containers. The SSH-only Infomaniak
  Cloud integration environment uses `compose.integration_test.yaml` and
  `.env.integration_test`; it preserves the same loopback ports, but starts
  Keycloak in production mode and uses the `genai-rag-mvp-integration` Compose
  project.
- `ragas-service` is an optional persistent Python job service for
  Infomaniak-backed RAGAS scoring. It has no published port, receives only
  prepared evaluation records through authenticated `rag-service` Operations
  APIs, and persists sanitized job state in its private `ragas-data` volume.
  It does not access application databases or storage.
  `rag-service` additionally owns a registered evaluation runner: it creates a
  temporary workspace per dataset, uploads/indexes packaged datasets, collects real answer
  and source-passage records, runs golden assertions separately, submits RAGAS
  records to the private evaluator, and persists run/report metadata in the RAG
  database. Interrupted runs expire without paid replay. Workspace cleanup
  and pending object deletions are retried using PostgreSQL state.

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
