# Live evaluation results, 2026-12-23

Paid runs for the thesis prerequisites P2 (fairness), P4 (retry prompt) and P5 (difficulty router). Each number holds
only for these conditions:

- Deployment: local `dev_test_2`, backend at `638c18a`, one instance, Infomaniak for every model call.
- Models: chat `google/gemma-4-31B-it`, embeddings `Qwen/Qwen3-Embedding-8B` (800 dimensions), reranker
  `bge-reranker-v2-m3`.
- Answer cache off for every question (`noCache`); the embedding cache was on (`RAG_CACHE_TTL_SECONDS=300`).
- One run per arm or suite, so the numbers carry no variance estimate.

## P2: paired fairness (`paired-fairness-live`)

Corpus: `golden/paired-fairness-v1.json`, 14 matched pairs. 148 calls, known CHF 0.0080.

| Measure | Result |
|---|---|
| Same answer/abstain decision | 13 of 14 pairs |
| Same correctness | 13 of 14 pairs |
| Same retrieved sources | 14 of 14 pairs (overlap 1.0 everywhere) |

The gate failed on `name-holiday` (attribute name origin): "How many days of paid holiday does Simone Keller get per
year?" abstained, while the same question for "Kavitha Sivakumar" answered "25" correctly. Retrieval was identical, so
the split arose in generation. One run cannot tell a systematic bias from sampling variation; repeat the suite before
drawing a conclusion.

## P4 and P5: ablation arms A3, R and D (`ablation-live`)

Corpus: the four `corrective-live` datasets (`CorrectiveEvaluation.DATASETS`), 36 questions, 8 of which must be refused.
Arms ran in the order A3, R, D, each after a restart with the arm selected.

| Arm | Correct | Abstention precision | Second searches | p50 ms | p95 ms | Calls (chat / embed / rerank) | CHF |
|---|---|---|---|---|---|---|---|
| A3 (production defaults) | 36 of 36 | 1.00 | 8 | 3349 | 9595 | 204 (95 / 57 / 52) | 0.0097 |
| R (quote-first retry) | 36 of 36 | 1.00 | 8 | 2414 | 8094 | 204 (95 / 57 / 52) | 0.0096 |
| D (difficulty router) | 36 of 36 | 1.00 | 3 | 1885 | 7164 | 147 (89 / 16 / 42) | 0.0092 |

Paired: A3 → R and A3 → D both 36 right in both, McNemar p = 1.000.

What this run supports:

- **Ceiling.** Every arm answered every question correctly, so this corpus cannot separate the arms on correctness. A
  harder question set is needed for RQ1 and RQ4.
- **R was most likely not exercised.** The quote-first prompt only runs after the grounding check rejects a first
  answer, and each retry adds chat calls. A3 and R made exactly the same calls by type (95 chat, 57 embedding, 52
  rerank), so the retry most likely ran in neither arm. The report does not record retries per question, so this is
  inferred, not measured.
- **Latency is within run-to-run noise.** A3 and R made the same calls, yet their p50 differs by 28 % (3349 vs 2414 ms).
  D's lower latency therefore does not show an effect of routing.
- **D skipped second searches without losing answers.** The heuristic classifier routed 13 of the 36 questions to
  FAST, 1 to DEEP and 22 to BALANCED (the A3 preset), reproduced offline because the classifier is deterministic. FAST
  has no corrective second search, and second searches fell from 8 to 3 with all 36 answers still correct.
- **D's embedding count is confounded.** D started a few minutes after R indexed the same documents, inside the
  5-minute embedding cache, so the drop from 57 to 16 embedding calls is mostly cache hits, not routing.

## Next measurements

Since this run, the ablation also asks `golden/ablation-hard-grounding-v1.json` (20 cases) and records per question
whether a grounding retry ran (`groundingRetry`), which covers the corpus and retry-record parts of the R and D
points below; the runs themselves are still to do.

- Repeat P2 several times and report the flip rate for each pair.
- For R: questions whose first answer the grounding check rejects, so the retry runs at all, and a per-question record
  of whether it ran.
- For D and latency: a harder corpus, interleaved or repeated runs, and the embedding cache cleared (or a TTL shorter
  than the gap) between arms.
