# RAG cost profile: what is measured, what is not, and how to decide

Workstream 7 of [optimization-plan.md](optimization-plan.md). This is an inventory from source
inspection at main `13e5d5e`. **No latency, token or cost number was measured for this document.**
It states what can already be measured, which gaps block a decision and what evidence would justify
a caching change. No code is changed.

## Query path and what each stage costs

`RagService.executeQuery` runs these stages in order. Only the stages marked "timed" are visible in
today's diagnostics.

| # | Stage | Where | External cost | Visible today |
|---|-------|-------|---------------|---------------|
| 1 | Planning (agent mode only) | `AgentService`, `QueryDiagnosticContext.stage("plan")` | One planner LLM call | Stage name, planner duration in the diagnostic, `rag.provider.calls{operation}` |
| 2 | Query preparation | `HybridRetriever` / `QueryPreparation` | None | Included in search duration |
| 3 | Query embedding | `RagQueryCache.embeddings`, span `rag.embedding` | One embedding call per cache miss | `rag.cache.hits/misses`, span with `rag.embedding.input_count`, provider timer |
| 4 | Hybrid search | `search.search` per prepared query, concurrent on virtual threads when more than one query | PostgreSQL | Span `rag.retrieval` (limit, filtered, result count), `searchDurationMs` |
| 5 | Rerank | `reranker.rerank`, stage `rerank` | Reranker provider call | Span `rag.rerank`, `rerankDurationMs` |
| 6 | Empty-evidence exit | `RagService` | None | `rag.query.outcomes{NO_EVIDENCE}`, `rag.retrieval.returned.chunks` |
| 7 | Document statistics | `GroundedGenerator.generate` calls the `metadata` function before the cache lookup | PostgreSQL, size unknown | **Not timed separately** |
| 8 | Prompt, context and answer-cache key | `GroundedGenerator` | CPU only | Not timed |
| 9 | Answer cache lookup | `queryCache.answer(key)` | Local or shared cache | `rag.cache.*`, `rag.query.outcomes{CACHED}` |
| 10 | Generation | `chat` model | Chat LLM call, dominant token cost | `rag.provider.calls`, `rag.query.duration` |
| 11 | Grounding verification | `GroundingVerifier` | Second LLM call | `rag.provider.calls`; decision recorded in the diagnostic |

Metrics that exist: `rag.query.duration{outcome}` (histogram with 1/5/15/30/60 s objectives),
`rag.query.outcomes`, `rag.query.errors`, `rag.retrieval.returned.chunks`, `rag.provider.calls`,
`.errors`, `.active`, `.rejected`, `.limit`, and `rag.cache.hits/misses/entries/evictions/errors`.
Per-query provider usage is attributed through `ProviderUsageStore` using the diagnostic query id.

## Stage timers (added after this inventory)

`rag.query.stage.duration{stage}` (timer with percentile histogram) now exists for `search` and
`rerank` (from the retrieval result, recorded in `RagService`) and for `statistics`, `prompt`,
`answer_cache`, `answer` and `grounding` (recorded in `GroundedGenerator`). The stage tag is a bounded
set. A cache hit records `statistics`, `prompt` and `answer_cache` but not `answer` or `grounding`, so
the share of a hit spent before the cache lookup can be read directly. The planner stage is still
visible only through its diagnostic duration and provider timer. Nothing about behavior, cache keys or
the persisted diagnostic schema changed, and no measurements have been taken yet.

## Findings from the code

1. **A cache hit does not skip retrieval.** The answer-cache key is built from the chat model id, the
   grounding model id, the instruction plus question, the sources and the context. All of those exist
   only after stages 3 to 7, so a hit still pays embedding (unless cached), search, rerank and
   statistics. It saves generation (10) and grounding (11), the two LLM calls.
2. **Embeddings are already cached and searches already run concurrently** for multi-query plans.
   Caching embeddings again would duplicate existing behavior.
3. **Statistics are loaded before the cache lookup** (stage 7). Whether that is avoidable depends on
   whether the statistics change the key. They do, because `sources` carries them into the key, so
   moving the lookup earlier would change what a hit means (citations could show stale statistics).
4. **The answer cache is bounded by entries (at most 10,000) and TTL (at most one hour)**, and its key
   includes the evidence, so it cannot serve an answer for changed documents.
5. **Timing gaps (closed by the stage timers above):** before the timers, stages 7 and 8 and the
   generation and grounding durations were not separate metrics.

## What would have to be measured first

Use the deterministic stubbed fixtures (the `load` Maven profile and the evaluation fixtures in
`tests/`); do not use paid providers for this.

1. Per-stage wall time for 1, 3 and 10 prepared queries on an empty, small and large library, cold
   and warm cache: embedding, search, rerank, statistics, generation, grounding. Stubbed providers
   need a configurable fixed delay so the split is meaningful; the stub delays are the assumption and
   must be written next to the results.
2. Database plans (`EXPLAIN (ANALYZE, BUFFERS)`) for the hybrid search and the statistics query on the
   large fixture.
3. Provider calls per query by operation, with and without cache hits, from `rag.provider.calls`.
4. Extraction and indexing queue behavior separately (`rag.indexing.executor.*`); it does not affect
   query latency.

## Decision rules

A caching or ordering change is justified only if the measurements show duplicate work worth more than
its risk, and it must keep: workspace and filter scoping, model ids, prompt version, evidence
freshness, citations, no-evidence behavior, retrieval hit rate, MRR and grounding results. Reject a
change that alters any of these on the evaluation fixtures, or that needs a stale-tolerant key.

Candidate hypotheses, each unverified:

- **H1** Statistics loading is a meaningful share of a cache hit. Test: time stage 7 on the large
  fixture. If small, do nothing.
- **H2** A retrieval-result cache keyed by workspace, filter, prepared queries and an index version
  would cut hit latency. Requires an index version that changes on every ingest, delete and approval,
  which does not exist today; without it this is unsafe.
- **H3** Rerank dominates retrieval latency. Test: stage split. Only then consider limiting
  candidates, and only with MRR unchanged.

## Smallest next step

Run the stage split above on the stubbed fixtures with the new `rag.query.stage.duration` timers and
record the results, with the stub delays, next to the hypotheses.
