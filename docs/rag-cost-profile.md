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
the share of a hit spent before the cache lookup can be read directly. The planner call is
recorded as `stage="plan"` by `AgentService` (success and failure alike), so agent-mode queries can be
split from direct ones. Nothing about behavior, cache keys or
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

## Measured stage split (stubbed providers, local)

Run with `RAG_STAGE_PROFILE=1 ./mvnw -pl rag-services/rag-service -am verify -Dtest=NoSuchTest
-Dit.test=RagStageProfileIT -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
-Djacoco.skip=true` (opt-in; skipped otherwise). 40 distinct questions per phase, real PostgreSQL via
Testcontainers, real `HybridRetriever`, `GroundedGenerator`, statistics and diagnostics stores.

Mean milliseconds per query. **Provider rows are the configured stub delays, not measurements**:
embedding 20, rerank 40, answer 300, grounding 150.

| Library | Phase | search | rerank | statistics | prompt | answer_cache | answer | grounding | total |
|---------|-------|-------:|-------:|-----------:|-------:|-------------:|-------:|----------:|------:|
| 100 chunks | cold | 38.9 | 43.2 | 11.4 | 0.2 | 0.0 | 303.4 | 153.2 | 576.9 |
| 100 chunks | cache hit | 9.5 | 43.0 | 8.0 | 0.2 | 0.0 | - | - | 75.0 |
| 5,000 chunks | cold | 60.0 | 43.0 | 7.5 | 0.1 | 0.0 | 303.1 | 153.1 | 590.2 |
| 5,000 chunks | cache hit | 24.2 | 43.0 | 6.7 | 0.1 | 0.0 | - | - | 85.7 |

An empty library exits after search and rerank (about 84 ms cold, 60 ms warm). The cells are the mean
of two runs, which agreed within about 2 ms per cell. Search on a cache hit excludes the 20 ms embedding because the embedding is
cached; on a cold query it includes it.

Conditions that limit what this shows: one machine (Apple M5 Pro, loopback database in a container),
800 vector dimensions (the repository default `RAG_EMBEDDING_DIMENSIONS`; a deployment that overrides it
was not checked), at most 5,000 chunks, one workspace, no concurrency,
no network latency to real providers, a JVM warmed by the first phase of each run (the 11 ms first
statistics cell is partly warm-up). Real provider latencies will be far larger and variable.

### What this says about the hypotheses

- **A cache hit saves the two LLM calls and almost nothing else.** Even with optimistic stub delays,
  generation plus grounding is about 456 of 577 ms cold, and everything a hit still pays (search,
  rerank, statistics) is 75 to 86 ms of which 43 is the rerank stub.
- **H1 (statistics) is not supported here.** 7 to 8 ms per query, roughly 8 to 10 percent of a hit, and
  most of that is one database round trip. Not worth changing the lookup order, which would also change
  what a hit means (finding 3).
- **H2 (retrieval-result cache) is not justified.** Search is 9 to 24 ms on a hit at 5,000 chunks and
  grows with library size, but a cache would need an index version that does not exist, and the
  absolute saving is small next to rerank and the LLM calls.
- **H3 (rerank dominates) cannot be judged**, because rerank is a fixed stub. Measure the real reranker
  latency before drawing any conclusion.
- Nothing here justifies changing caching. The decision rules above still apply to any future change.

## Smallest next step

Repeat the split against the real Infomaniak providers in a controlled, budgeted run to replace the stub
rows, on a larger library and at the dimension size the deployment actually configures. That is a paid evaluation and needs an
explicit decision; this document does not authorize it.

## Real-provider stage split: how to run it (paid, run by the owner of the keys)

The stubbed split above cannot show real provider latency. The query path already records
`rag.query.stage.duration{stage}` for `plan`, `search`, `rerank`, `statistics`, `prompt`, `answer_cache`,
`answer` and `grounding`, so a real run needs no code change, only queries against a stack that is
configured with the real providers and a reader for those timers. `scripts/testing/stage-split.py`
is that reader. It only reads; it sends no queries and needs no provider key.

Cost: each query is one embedding, one rerank, one answer and one grounding call, plus one planner call
in agent mode (about 4 paid calls per direct query). A useful run is small: about 5 cold queries with
different questions, then the same 5 again (answer cache hits), on a library of realistic size.

Steps:

1. Start or pick a stack that uses the real providers (dev, integration or a local compose run). Keep its
   keys in your own environment; they are not needed by the script.
2. Make `/actuator/metrics` reachable. Only `/actuator/health` is public: any other actuator path needs an
   authenticated caller. Provide a bearer token in `RAG_METRICS_BEARER` (or a session cookie in
   `RAG_METRICS_COOKIE`) and a base URL that reaches the rag-service port directly, not through the
   frontend, which proxies only `/api`. If the service port is not published, this step is the blocker.
   On a local compose stack that does not publish the service port (such as `dev_test_2`), a throwaway container on
   the stack's network reaches it without changing the stack. The network is named `<project>_rag-network`; for
   `dev_test_2` the base URL is `http://rag-service:8080`, and `/actuator/health` answers there while
   `/actuator/metrics` answers 401 without a token (checked 2026-12-18; no token was available to check the rest):

   ```sh
   docker run --rm --network genai-rag-mvp-dev-test-2_rag-network \
     -e RAG_METRICS_BEARER -v "$PWD/scripts/testing:/s:ro" -v "$PWD:/out" -w /out python:3-alpine \
     python -I /s/stage-split.py snapshot --base-url http://rag-service:8080 --out before.json
   ```

   Use `report ... --since before.json` the same way for step 5. Export `RAG_METRICS_BEARER` in your shell first
   (a bearer token for the `rag-api` audience); `-e RAG_METRICS_BEARER` passes it through without printing it.
3. Take a baseline: `python3 scripts/testing/stage-split.py snapshot --base-url URL --out before.json`
4. Run the queries (UI or API).
5. Read the split: `python3 scripts/testing/stage-split.py report --base-url URL --since before.json`
6. Repeat steps 3 to 5 for the cache-hit pass and compare. Record the tables here, with the date, the
   library size, the embedding dimension and which models were configured.

Read the result against the decision rules above. The `max` column is a running maximum and is shown only
when it grew inside the window. No result has been recorded yet.
