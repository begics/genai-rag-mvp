# Erasure and Audit Trail (P3)

This document records the erasure walk-through for deleting a document in `genai-rag-mvp` across all stores, caches, logs, traces, and the append-only audit trail.

## Per-store inventory

| Store | What it holds | Behavior on file delete (`StorageQuotaService.delete`) | Retained copy / caveat |
|---|---|---|---|
| **Object storage (S3 / RustFS)** | Original uploaded object (`uploads/<workspaceId>/...`). | `objects.delete(key)` runs in `afterCommit()` (or immediately when no transaction synchronization is active). The row in `pending_object_deletions` is deleted immediately when `objects.delete(key)` succeeds; failures remain queued for `retryObjectDeletions()` every 30s. | Temporary failure in S3 leaves the object queued until the retry succeeds (durable, at-least-once). |
| **PostgreSQL index (`documents`, `chunks`)** | Document metadata, chunk text, full-text `search_vector`, and `embedding` vectors. | `documents.deleteBySource(workspaceId, key)` removes the document row; `chunks` cascades via `ON DELETE CASCADE` (`V1__initial_schema.sql`). | None. |
| **PostgreSQL upload & provenance (`uploaded_objects`, `scholarly_sources`)** | Upload record and optional open-text/scholarly import provenance. | `uploaded_objects` row is deleted; `scholarly_sources` cascades via `ON DELETE CASCADE` (`V46__add_scholarly_source_metadata.sql`). | None. |
| **PostgreSQL diagnostics (`query_diagnostics`)** | 7-day JSONB snapshot of query question, context, answer, and `response.sources[]`. | `QueryDiagnosticsStore.deleteByDocumentIds(workspaceId, documentIds)` removes rows whose `detail->'response'->'sources'` references the deleted document ID(s) inside the same transaction. `answer_feedback.diagnostic_id` is set to `NULL` via `ON DELETE SET NULL` (`V28__query_diagnostics.sql`). | Feedback rows retain their own rating/comment text without the deleted source excerpt or diagnostic link. Diagnostics from queries that did not cite the deleted document expire after 7 days. |
| **Answer cache (`RagQueryCache` — Caffeine + Redis)** | Cached `QueryResponse` objects (answer text and cited `SourceReference` excerpts). | `GroundedGenerator` stores answers under `<workspaceId>:<sha256>`. `StorageQuotaService.delete` calls `queryCache.invalidateWorkspaceAnswers(workspaceId)` after commit, evicting matching keys from the local Caffeine cache and deleting `rag:query-cache:answer:<workspaceId>:*` in Redis via `SCAN` + `DELETE`. | In a multi-instance deployment, other instances' local Caffeine caches hold evicted entries only until their `rag.cache.ttl-seconds` (default 300s, max 1h). |
| **Embedding cache (`RagQueryCache` — Caffeine + Redis)** | Raw `float[]` vectors keyed by SHA-256 of `(modelId, text)`. | Not evicted on document delete; entries expire after `rag.cache.ttl-seconds` (default 300s). | Contains no document ID, filename, or source text—only hash-keyed numeric vectors. |
| **Audit trail (`audit_events`, `V51__audit_trail.sql`)** | Hash-chained append-only log of actor, workspace ID, HTTP method, path, status, timestamp, `previous_hash`, and `hash`. | Intentionally **not** deleted (`audit_events_no_update` trigger blocks `UPDATE` and `DELETE`; no FK to `workspaces`). | Never stores question text or document content (`AuditFilter.java`). Outlives erased files and workspaces for tamper-evident record-keeping. |
| **Application logs & OpenTelemetry traces** | Structured logs and spans (`TraceOperations`, `GroundedGenerator`). | No erasure hook needed: spans record bounded attributes only (`rag.model_role`, `rag.answer.model`, `rag.answer.source_count`, `rag.diagnostic.id`, `error.type`) and `AuditFilter` omits request bodies. | External opt-in exporters (`compose.langfuse.yaml`, `compose.langsmith.yaml`) follow their own retention policies if enabled. |

## Verification

- `RagQueryCacheTest`: verifies workspace-scoped answer caching, local + Redis `SCAN`/`DELETE` invalidation without affecting other workspaces, and graceful local eviction if Redis `SCAN` fails.
- `StorageQuotaServiceIT`: verifies `deleteByDocumentIds`, `deleteBySource`, `invalidateWorkspaceAnswers`, `objects.delete`, and immediate `pending_object_deletions` cleanup on file deletion.
- `AuditTrailIT` / `AuditFilterTest`: verifies append-only hash chaining and absence of request bodies.
