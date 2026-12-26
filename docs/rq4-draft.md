# RQ4: draft for the advisor (2026-12-26)

Status: draft, not agreed. The original wording is in the
[proposal](superpowers/specs/2026-12-21-reanalysis-course-coverage-and-thesis-proposals.md).

## Proposed question

> **RQ4 — Deployment and operations.** What do the choice of answer model and the routing of questions change in
> quality, latency and cost when the search stays the same?
>
> - **RQ4a (router):** Can a rule-based router that chooses Fast, Balanced or Deep for each question save model calls
>   and cost without a relevant loss of correct answers, compared with always using Balanced?
> - **RQ4b (local model):** How do quality, latency and provider cost change when an open-weight model on a laptop
>   writes and checks the answers instead of the model hosted by Infomaniak?
> - **RQ4c (provider failure):** How does the application behave during a replayed provider incident (rate limit,
>   outage, connection failure), and does it recover without manual action?

## What changes from the original

| Original | Proposal | Reason |
|---|---|---|
| Whole pipeline on a local model | Only the answer model is local; embeddings and reranking stay hosted | Changing one component makes the difference attributable to it |
| Router as prompt baseline, embedding classifier and LoRA-adapted small model | Rule-based router only | Fits the remaining time; the learned variants become future work |
| Replayed provider incident | Unchanged | Already implemented as an automated test |

## Method

- **Data:** 200 synthetic grounding questions, 120 of which the sources cannot answer; for the router also the hard
  question set.
- **Measures:** correct answers, correct refusals, p50 and p95 latency, provider calls and known cost in CHF.
- **Comparison:** the same questions in both conditions, paired per question, with a sign test. For the router the
  questions whose preset changed are also reported on their own.
- **"Equal quality":** a margin agreed before the final runs; proposal: at most 3 percentage points fewer correct
  answers. A non-significant difference alone does not show equality.
- **Incident:** faults are injected at a local stand-in for the provider, without calls to the real one.

## First results (pilot, 25–26 December 2026)

| | Correct of 200 | p50 | Known provider cost per run |
|---|---|---|---|
| Hosted model, always Balanced (3 runs) | 180, 180, 180 | 4.0 s | CHF 0.145 |
| Hosted model with router (2 runs) | 183, 182 | 2.7 s | CHF 0.133 |
| Local model Qwen3.8-27B, 4-bit, always Balanced (1 run) | 186 | 17.3 s | CHF 0.006 |

- Neither the router nor the local model differed measurably in quality (p = 0.63 and p = 0.48).
- On the 200-question set, routing reduced median latency by about a third and known provider cost by 8 %.
  Local generation took about four times as long at the median. Its cost excludes hardware and electricity.
- In the incident replay, rate limits, outages and connection failures lead to a "try again" response, and the
  application recovers by itself.

- On 63 hard questions, always Balanced and the router both had 61, 62 and 62 correct in three runs; no question
  changed. The router made 5 % fewer calls (1,001 to 955). Known cost fell from CHF 0.095 to CHF 0.092 across
  three runs per arm. Median latency fell from 2.7 to 2.2 seconds, while p95 rose from 6.7 to 9.2 seconds.
  Agree on an acceptable p95 before deciding whether the savings justify this trade-off. Keep these results
  separate from the 200-question comparison and from the cited-first grounding experiment.

Details: evaluation results of [25 December](evaluation-results-2026-12-25.md) and
[26 December](evaluation-results-2026-12-26.md).

## Limits to state in the thesis

- Only synthetic question sets. The hard set is at its ceiling, so it can show a large loss but not a small one.
- Answers within one run are not independent: two pairs of runs with identical settings differed with p = 0.021 in the
  sign test. The final comparison needs more runs per condition and a test that treats the run as the unit.
- One local run, one model, one laptop (Apple M5 Pro, 48 GB), and a newer application release than the hosted runs.
- Scoring partly depends on wording. Hardware and electricity are not included in the cost.

## Decisions needed from the advisor

1. Is the narrower RQ4 acceptable, with the learned routers as future work?
2. Is a margin of 3 percentage points suitable for "no relevant loss"?
3. Are two more local runs and more router runs enough evidence, or is a second model expected?
