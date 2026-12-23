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

## P4 and P5, second run: extended corpus (`ablation-live`, 22:41–23:07)

Same deployment, backend at `59d7a91`. Corpus: the four `corrective-live` datasets plus a first draft of
`golden/ablation-hard-grounding-v1.json` (20 cases), 56 questions, 11 of which must be refused. Arms ran in the order
A3, R, D; before each, `rag-service` was recreated with the arm and the `rag:query-cache:*` keys in Redis were deleted,
so no embedding came from an earlier arm. Total known cost CHF 0.087.

| Arm | Correct | Refused of 11 | Grounding retries (accepted) | p50 ms | p95 ms | Calls | CHF |
|---|---|---|---|---|---|---|---|
| A3 | 53 of 56 | 10 | 0 (0) | 4346 | 11610 | 311 | 0.0297 |
| R | 53 of 56 | 10 | 0 (0) | 3782 | 10600 | 311 | 0.0293 |
| D | 52 of 56 | 10 | 1 (1) | 3503 | 9672 | 289 | 0.0281 |

Paired: A3 → R 53 right in both, none discordant; A3 → D 52 right in both, 1 right only in A3; McNemar p = 1.000 for
both. The comparison table printed abstention precision 0.91 / 0.91 / 0.83 because the scorer counted answers that
correct a false premise ("the text does not state that …") as refusals; with that fixed (an answer containing every
expected value is not an abstention), precision is 1.00 in all three arms.

What this run supports:

- **The draft corpus interfered with two older cases.** Its travel policy (hotel limits, train classes) gave every arm
  an answer to `de-missing-bahn`, which must be refused, and replaced the hotel limit in `hard-three-part`. Both
  failures come from the corpus, not the arms. The hard set now uses a remote-work and IT-equipment policy instead, and
  a test keeps it off the other datasets' topics; its questions on that policy differ from the ones run here.
- **The new questions separate a little.** Of the 20, A3 and R answered 19, D 18. All three arms answered the German
  version-conflict question with the superseded value (CHF 0.65 instead of 0.70 per kilometre): a consistent failure.
- **R was still not exercised, now measured.** A3 and R ran no grounding retry at all. Values derived from stated facts
  and false premises did not make the check reject a first answer; the one retry (D, `hard-derived-approval`,
  accepted) was a one-off.
- **D's differences are not routing.** D's extra failure (`hard-version-km`) and its one retry were on questions the
  router sends to BALANCED, the A3 setting, so they show run-to-run variation. D made 22 fewer calls (7 %) and cost
  5 % less; its lower latency remains within the spread between A3 and R, which ran the same path.

## Next measurements

- Repeat P2 several times and report the flip rate for each pair.
- Run A3, R and D again on the hard set as it is now (remote-work policy, no overlap with the other datasets).
- For R: the grounding check rejected no first answer on either corpus, so R cannot be judged by asking more questions
  of this kind. It needs cases built to fail the check (for example passages that support only part of a tempting
  answer), or a measurement of the retry prompt on first answers that a stricter verifier rejects.
- For D and latency: several runs per arm, interleaved, so run-to-run variation can be told apart from the routing
  effect; the router changes only the questions it sends to FAST or DEEP, so report those separately.
