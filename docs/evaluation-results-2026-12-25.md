# Evaluation results, 2026-12-25: ablation (D1) and a local answer model

Both used the grounding set (200 cases, 120 of them unanswerable from the sources) on dev_test_2. Reports:
`tests/results/ablation-rounds/d1-grounding/` and `tests/results/ablation-rounds/local-qwen3.8-27b/` (git-ignored).

## Ablation, release `5238403`

The owner stopped the series after 14 of 36 planned runs. The hard question set was run a day later, for A3 and D only ([results](evaluation-results-2026-12-26.md)).

| Arm | Adds | Runs | Correct of 200, mean | Questions that changed between runs | p50 ms | p95 ms | CHF per run | Calls per run |
|---|---|---|---|---|---|---|---|---|
| A0 | hybrid search and reranking | 2 | 181.5 | 5 | 2546 | 7688 | 0.158 | 810 |
| A1 | neighbour passages, per-document cap | 2 | 180.5 | 13 | 2981 | 7897 | 0.158 | 810 |
| A2 | corrective grader, second search | 3 | 181.7 | 13 | 3279 | 9463 | 0.145 | 958 |
| A3 | grounding retry | 3 | 180.0 | 10 | 4019 | 10657 | 0.145 | 955 |
| A4 | planning agent | 2 | 182.0 | 8 | 4636 | 15042 | 0.166 | 1152 |
| D | A3 with the difficulty router | 2 | 182.5 | 7 | 2705 | 9798 | 0.133 | 897 |

- No step changed correctness measurably (paired sign tests, p between 0.50 and 0.85).
- Against A3 the router had a 33 % lower p50 and 8 % lower known cost. On the 60 questions whose preset it changed,
  2 got better and 2 worse. This is no evidence of a loss, but not a proof of equal quality either. Two of D's calls
  have no recorded cost.
- This set cannot show what the corrective steps gain on hard questions. **P2 decision:** first kept off for that
  reason; the owner then chose to use the router. It is on in Compose, behind the Ask page's default Auto depth. The
  hard set was measured on [26 December](evaluation-results-2026-12-26.md).
- Known cost CHF 2.10; killed and stopped runs add roughly CHF 0.25.

## Local answers: Qwen3.8-27B on the owner's Mac, release `191a285`

`Qwen3.8-27B-UD-Q4_K_M.gguf` (Unsloth, 16.6 GB) in llama.cpp 1.2.0 on an M5 Pro with 48 GB, thinking off, temperature
0, replacing only the chat model ([local answers](local-rag-models.md)). One run of arm A3, compared with D1's three
A3 runs answered by `google/gemma-4-31B-it` on Infomaniak.

| | Local, 1 run | Infomaniak, 3 runs |
|---|---|---|
| Correct of 200 | 186 | 180, 180, 180 |
| Unanswerable questions handled correctly (120) | 110 | 101 |
| Answerable questions correct (80) | 76 | 79 |
| p50 / p95 | 17.3 s / 28.7 s | 4.0 s / 10.7 s (medians) |
| Known provider cost | CHF 0.006 | CHF 0.145 |

- Against the hosted majority, 11 questions were better and 7 worse (sign test p = 0.48): **no measurable difference**.
- The checks match wording, which moves both sides. Four of the seven "worse" answers look right to a reader ("0.50 kg"
  for 0.5, "Three" for 3, two German refusals), and several of the eleven "better" ones differ only in how the refusal
  is worded ("No budget is recorded").
- Real differences: the hosted model gave a password quoted in an attack example and counted UNKNOWN as zero when told
  to; the local model refused both. The local model answered two questions about an absent project with another
  project's facts and lost one percentage answer to the grounding check.
- Speed: about 15 tokens/s written and 270 read. Questions ran one at a time; the Mac had swapped about 4 GB.
- Limits: one local run, a newer release than the hosted runs, one synthetic set. Power and hardware are not priced.
- A first attempt stopped after about 85 questions, when Docker (8 GB) ran out of memory during another project's image
  build and rag-service was killed. Docker has 10 GB since.
