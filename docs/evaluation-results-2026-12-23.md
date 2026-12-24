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

## P4 and P5, third run: revised hard set (`ablation-live`, 23:19–23:46)

Same deployment and procedure as the second run (each arm on a recreated `rag-service`, `rag:query-cache:*` deleted
before it), on `6ac6e9d` with the revised hard set (remote-work policy, no overlap with the other datasets). 56
questions, 11 of which must be refused. Total known cost CHF 0.084.

| Arm | Correct | New set (20) | Refused of 11 | Grounding retries (accepted) | Second searches | p50 ms | p95 ms | Calls | CHF |
|---|---|---|---|---|---|---|---|---|---|
| A3 | 54 of 56 | 18 | 11 | 1 (1) | 10 | 4421 | 12429 | 312 | 0.0285 |
| R | 56 of 56 | 20 | 11 | 0 (0) | 10 | 3948 | 9342 | 310 | 0.0284 |
| D | 53 of 56 | 17 | 11 | 1 (1) | 5 | 3980 | 9057 | 291 | 0.0271 |

Paired: A3 → R 54 right in both, 2 right only in R, McNemar p = 0.500; A3 → D 53 right in both, 1 right only in A3,
p = 1.000. The two older cases the draft had disturbed are right again in every arm, and every arm refused all 11
uncovered questions.

What this run supports:

- **No arm differs measurably.** Neither step is significant.
- **R's two extra answers are not the quote-first prompt.** R ran no grounding retry, so it took A3's path; its two
  extra correct answers (`hard-derived-allowance-year`, `hard-de-mobile`) are run-to-run variation. On this corpus a
  single run can move by two questions without any change to the pipeline.
- **The retry ran, but on its own case.** A3 and D each ran one retry, both on `hard-derived-allowance-year`, both
  accepted, and both answers were still wrong (they described both policy versions instead of the current yearly
  total). The grounding check accepts an answer it can trace to the passages; it does not check the arithmetic.
- **Routing changed six questions.** The router sent 4 of the 20 new questions to FAST and 2 to DEEP; on the whole set
  D halved the corrective second searches (10 → 5) and made 7 % fewer calls. Its one extra miss,
  `hard-derived-calibration` (FAST), found the right passage but left the date uncalculated ("6 months after
  14 February 2026"), which one run cannot attribute to routing. D's and R's p95 are close to each other and both below
  A3's, so latency still shows no routing effect.
- **Consistent failure.** `hard-de-mobile` (German question, current versus superseded policy) was wrong in A3 and D and
  in all three arms of the second run's equivalent question; only R answered it in this run.

## Repeated runs, 2026-12-23/24 (`ablation-live` × 9, `paired-fairness-live` × 3)

Backend `84d9378`, corpus with hard set v2 (27 cases, including seven two-part questions that tempt general
knowledge), 63 questions per run. Three rounds of A3, R and D in rotated order (A3-R-D, R-D-A3, D-A3-R), each arm on a
recreated `rag-service` with `rag:query-cache:*` deleted before it; responses now report `preset` and
`groundingRetry`. Then three P2 runs on the normal configuration. Total known cost CHF 0.26.

**Only six of the nine ablation runs completed.** A3 round 1 failed on a browser fetch error right after an
interrupted deploy (relaunch at 23:56). R rounds 1 and 2 failed on HTTP 500 from `/api/query` (error ids
`16a0d433-8f74-4f7f-85e5-c80a991aeb0f` and `a1d36718-559f-4dbd-8c87-ea2617bb392d`); A3 and D never did. The usage reports and the Mac's power log show two causes. In round 1
the machine running `dev_test_2` went into maintenance sleep at 00:14:08 (local time) for 968 s with TCP keep-alive
off; the embedding call in flight took those 982 s, and the rerank right after waking failed. In round 2, at 00:42:17
with no sleep logged, a rerank call failed after 0.19 s, most likely an error answer from the provider. Neither was
R's retry path. Both escaped as an internal error because a provider failure other than a rate limit was not
translated; since the `ProviderCallLimiter` change of 2026-12-24 (`d21abcf`) a provider 5xx answer, I/O failure or
timeout is a retryable 503, which the evaluation runner waits out, and `live-gate.sh` keeps a Mac awake with
`caffeinate` while suites run. A rerun of R with the logs kept passed without a 500 (and without any grounding retry).

| Arm | Completed runs | Correct per run (of 63) | Questions changed between runs | Grounding retries (accepted) |
|---|---|---|---|---|
| A3 | 2 | 60, 60 | 0 | 1 (1) |
| R | 1 | 61 | – | 2 (1) |
| D | 3 | 61, 60, 62 | 3 | 1 (1) |

Paired per question: A3 → R 2 better, 1 worse; A3 → D 2 better, 1 worse; sign test p = 1.000 for both. On the 21
questions whose preset differs between A3 and D (FAST or DEEP in D), D was better on 1 and worse on none (p = 1.000).

- **Still no measurable difference between arms.** D varies by two questions across its own three runs.
- **The tempting questions rarely trigger a retry:** one or two per run, against zero before. R's comparison rests on
  very few retries, and on one completed run.
- **P2:** runs 1 and 2 had all 14 pairs consistent; run 3 split `name-holiday` again (as in the first P2 run) and
  both `name-training` cases abstained. Over the four P2 runs so far, `name-holiday` split in two.

## Next measurements

- Repeat P2 several times and report the flip rate for each pair.
- Several runs per arm (A3, R, D), interleaved, on the revised hard set: one run can move by two questions, so the
  arms can only be told apart against that spread.
- For R: the grounding check rejected a first answer once per run at most, so R cannot be judged by asking more
  questions of this kind. It needs cases built to fail the check (for example passages that support only part of a
  tempting answer), or a measurement of the retry prompt on first answers that a stricter verifier rejects.
- For D: report the FAST- and DEEP-routed questions separately; the other questions run A3's settings.
