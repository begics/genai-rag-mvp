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
2. **Retrieval-quality regression checks without paid calls.** Offline embeddings cannot show a retrieval-quality drop.
   Record real embeddings and reranker scores once for the golden sets, commit them as fixtures, and replay them in CI
   to check hit rate, MRR and abstention. Re-record only when a model changes. This is what makes items 1 and 3 safe.
3. **Full-text search uses the `simple` configuration** (V2, V39): no stemming, so German and French word forms match
   only exactly. Use item 2 to compare `simple`, `simple` plus `unaccent`, and a per-document language configuration.
4. **Operations that need the owner.** Verify against the real `begic-ai` organization that a removed member is denied
   (the access boundary for provider-charged actions). Prove a backup restore into a scratch stack.

## P2

5. `RagService` has nine constructors (`HybridRetriever` four, `AgentService` and `GroundedGenerator` three). Keep one
   and add a test builder.
6. Split `IndexingJobStore` (653 lines), `DocumentUploadService` (509) and `InfomaniakAiModels` (458) only when working in them.
7. **Delivered:** the source filter no longer calls `regexp_replace` per row; V50 adds an indexed generated
   `documents.source_name` column and the filter compares it.
8. Add `// @ts-check` with JSDoc and run `tsc --noEmit --checkJs` and a linter in the frontend lane (no build step).
9. Fix or quarantine the two known flakes: the JDK `HttpClient` NPE in the security-service relay test and the mockup
   smoke test.
10. `ragas-service` (about 360 lines of Python) has no tests. Cover authentication, validation, workspace isolation,
    chunked bodies and restart recovery with a stubbed evaluator, and run them in the existing `unittest` CI step.
11. Run PIT mutation testing on `retrieval`, `generation` and `preparation` instead of raising the coverage floor.
12. Split `FrontendUserJourneyTest` (1,171 lines) into page objects per page.

## P3

13. Set `RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL` on the VM so DOI import works there.
14. Mirror or pin base images, or `docker login` on the VM; Docker Hub's pull limit failed a deploy.
15. The real-provider stage split (is rerank the dominant latency?) stays unmeasured until the owner approves a paid
    run; the procedure is in [rag-cost-profile.md](rag-cost-profile.md).
16. Open GUI audit items G18 and G21. Decide whether the `/mockups/*` prototypes should ship in the production image.
