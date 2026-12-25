# Optimization plan, round 2

Status: proposal with the first items delivered on `chore/optimization-round-2`. Baseline: main at `76948be`.
This round follows [optimization-plan.md](optimization-plan.md) (historical: it describes two web clients, and only the
redesigned one remains) and its [report](optimization-report.md). It was written from source inspection only; nothing
below was measured unless it says so.

## P1

1. **Check vector search with many workspaces.** One HNSW index covers all chunks and the workspace filter is applied
   through a join to `documents` (`JdbcDocumentStore.search`, with `hnsw.iterative_scan = relaxed_order`). The only stage
   profile (`RagStageProfileIT`) used one workspace and at most 5,000 chunks. Add an opt-in IT with about 50 workspaces,
   compare recall@k with an exact search, record p50/p95 and `EXPLAIN (ANALYZE, BUFFERS)`. Only if it degrades, copy
   `workspace_id` and `embedding_model` onto `chunks` and tune `hnsw.ef_search` / `hnsw.max_scan_tuples`.
   **Delivered as the opt-in `MultiWorkspaceVectorSearchIT`** (`RAG_MULTI_WORKSPACE=1`; synthetic 800-dimension vectors,
   one topic per workspace, local Testcontainers PostgreSQL, vector part of the search only). Result: 30 workspaces x 600
   chunks gave recall@10 0.985 for on-topic queries (p95 8 ms) and 0.68 for random unrelated queries, whose neighbours
   are nearly equidistant in random data; 150 workspaces x 600 chunks (90,000 chunks) gave recall@10 1.000 for both
   kinds, no short result sets and p95 12 ms. No degradation was found at this size, so the migration is not
   justified. Not covered: real embeddings, text search fusion, concurrency, much larger libraries.
2. **Retrieval-quality regression checks without paid calls.** Offline embeddings cannot show a retrieval-quality drop.
   Record real embeddings and reranker scores once for the golden sets, commit them as fixtures, and replay them in CI
   to check hit rate, MRR and abstention. Re-record only when a model changes. This is what makes items 1 and 3 safe.
3. **Full-text search uses the `simple` configuration** (V2, V39): no stemming, so German and French word forms match
   only exactly. Use item 2 to compare `simple`, `simple` plus `unaccent`, and a per-document language configuration.
   **Checked, no decision possible yet:** the only multilingual golden set (`multilingual-grounding-v1.json`) has three
   documents and about ten questions; every other set is English. That is too little to rank configurations, and the
   vector side of the hybrid search already uses a multilingual model. Needed first: a multilingual set of at least
   about 100 questions over real German and French documents.
4. **Operations that need the owner.** Verify against the real `begic-ai` organization that a removed member is denied
   (the access boundary for provider-charged actions); dropped by the owner on 2026-12-25, not tested. Prove a backup restore into a scratch stack.

## P2

5. **Delivered for `RagService`:** its test-only constructors moved to `RagServices` in the test sources, leaving the
   Spring constructor and the full one. `HybridRetriever` (four), `AgentService` and `GroundedGenerator` (three) still
   have overloads.
6. Split `IndexingJobStore` (653 lines), `DocumentUploadService` (509) and `InfomaniakAiModels` (458) only when working in them.
7. **Delivered:** the source filter no longer calls `regexp_replace` per row; V50 adds an indexed generated
   `documents.source_name` column and the filter compares it.
8. Add `// @ts-check` with JSDoc and run `tsc --noEmit --checkJs` and a linter in the frontend lane (no build step).
9. The two known flakes: the JDK `HttpClient` NPE in the security-service relay test did not recur in five local
   repeats of the module (the gateway has used Apache HttpClient 5 since `459f452`); the mockup smoke flake was not
   investigated. Keep both listed until CI shows a clean streak.
10. **Delivered:** `scripts/testing/test_ragas_service.py` covers authentication, validation, workspace isolation, chunked
    bodies, failure redaction and restart recovery with a stubbed evaluator, and runs in the existing `unittest` CI step.
11. **Delivered as an opt-in `pit` profile** (not in the default build or CI; command in the root `pom.xml`). PIT 1.20 cannot
    read Java 27 class files; 1.31.1 can. Unit tests only (`*IT` excluded, so `StorageQuotaService` shows as uncovered).
    First results: `retrieval` 82% of 184 mutants killed, `generation` 85% of 100 (most survivors are stage-timing
    arithmetic), `preparation` 77% of 1,294. The weakest class was `TextChunker` (63%); `TextChunkerMarkdownBoundaryTest`
    pins the heading and code-fence rules and raised it to 72%. The remaining survivors there are mostly page mapping.
    Next candidates: `CorrectiveRetriever`, `HybridRetriever`, `IndexingJobWorker`, `DocumentUploadService`.
12. Split `FrontendUserJourneyTest` (1,171 lines) into page objects per page.

## P3

13. Set `RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL` on the VM so DOI import works there.
14. Mirror or pin base images, or `docker login` on the VM; Docker Hub's pull limit failed a deploy.
15. The real-provider stage split (is rerank the dominant latency?) stays unmeasured until the owner approves a paid
    run; the procedure is in [rag-cost-profile.md](rag-cost-profile.md).
16. Open GUI audit items G18 and G21. Decide whether the `/mockups/*` prototypes should ship in the production image.
