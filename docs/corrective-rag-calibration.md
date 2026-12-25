# Corrective retrieval: measuring and calibrating

Corrective retrieval checks the retrieved passages before an answer is written (design:
`docs/superpowers/specs/2026-12-19-corrective-rag-design.md`). Two settings decide how often a model is asked:

| Setting | Default | Meaning |
|---|---|---|
| `RAG_CORRECTIVE_SCORE_UPPER` | `0.5` | Best reranker score at or above this: the evidence fits, no model call |
| `RAG_CORRECTIVE_SCORE_LOWER` | `0.01` | Best score below this: the evidence does not fit, no model call; passages below it are dropped |

Between the two, the answer model grades the passages. Reranker scores differ between models, so the thresholds are set
from a measurement with the rerank model in use (see the table at the end).

## Run the measurement (paid)

```sh
RAG_LIVE_SUITES=corrective-live sh scripts/testing/live-gate.sh
```

The suite indexes the synthetic corpora in `tests/rag-evaluation/src/test/resources/golden/corrective-grounding-v1.json` and `multilingual-grounding-v1.json` (German and French, also across languages)
(paraphrased questions, questions the documents do not cover, multi-part questions), asks every question and writes
`tests/rag-evaluation/target/corrective-evaluation-report.json`. It fails if an uncovered question is answered or fewer
than 80 % of covered questions are answered correctly.

The suite pauses 1.5 s between questions (`RAG_EVAL_QUESTION_PAUSE_MS`) and asks a question again, after 30 s and
then 60 s, when the service answers that the model provider is busy (429 or 503); several runs in a row can still hit
Infomaniak's rate limit, so leave some minutes between runs. Each case in the report includes the start of its answer.

The suite also asks six hard-retrieval questions (`corrective-hard-grounding-v1.json`: multi-document, misspelled,
synonym with a decoy, very short, two-step, cross-language). They are reported as `hard.searchedAgain` and
`hard.rescued` and are not part of the pass mark: they show whether the second search earns its cost.

The report's `summary` gives:

- `correct.<category>`: right answers or abstentions per kind of question;
- `searchedAgain`, `rescued` (searched again, then answered correctly) and `wrongCorrections` (searched again, still
  wrong);
- `abstentionPrecision`: the share of abstentions that were for uncovered questions;
- `medianMillis.firstSearch` and `medianMillis.searchedAgain`: the cost of the second search in time;
- `topScore.answered` and `topScore.uncovered`: the best reranker score ranges of correctly answered and of uncovered
  questions.

## Choose the thresholds

- Set `upper` just above the highest `topScore.uncovered`, so no uncovered question skips the model check.
- Set `lower` just below the lowest `topScore.answered`, so no answerable question is discarded without a model check.
- If the two ranges overlap, keep the defaults wider apart; the model grading decides the overlap.

Record the chosen values, the rerank model and the report date here when they change.

| Date | Rerank model | upper | lower | Notes |
|---|---|---|---|---|
| — | — | 0.5 | 0.05 | First defaults, before any measurement |
| 2026-12-19 | rerank model of `dev_test_2` (Infomaniak) | 0.5 | 0.01 | First paid run, 22 questions: answered 0.071 to 0.999, uncovered at most 0.227 (five below 0.008); a French question on an English document scored 0.026 and was wrongly cut off at 0.05, so `lower` went to 0.01 to send such cases to the grader |

### Results of 2026-12-19 (VM, `f5c23eb`, thresholds 0.5 / 0.01)

22 questions, 129 provider calls (known cost CHF 0.005; 35 calls without a published price). Paraphrased 6 of 6,
multi-part 2 of 2, German and French 7 of 7 (including both cross-language questions), uncovered questions 7 of 7
abstained once the check recognised wordings such as "the sources do not provide information", "ne fournissent pas
assez d'informations" (the suite's abstention check was widened accordingly). Second searches: 7, none rescued an
answer and none made one wrong; median time 1.2 s without and 1.5 s with a second search. Abstention precision 1.0.

### Results of 2026-12-20 (VM, `91b8e15`, thresholds 0.5 / 0.01): passed

28 questions, 161 provider calls (known cost CHF 0.007; 44 calls without a published price). All 28 right: paraphrased
6/6, multi-part 2/2, uncovered 4/4 and 3/3 (abstained), German and French 7/7, hard-retrieval 6/6. The second search
ran 7 times, all on uncovered questions, and rescued nothing; on the six hard questions the first search (hybrid
search, reranking and the grader) already found the answer, so no second search was needed. In a corpus this small
the second search mostly confirms that a question is not covered, at about 0.4 s and two to three extra calls each
time; whether it rescues answers in a real library is best read from `rag.crag.rescued` against
`rag.crag.corrections` over time.

### Results of 2026-12-25 (dev_test_2, grounding set, dev/test split): thresholds unchanged at 0.5 / 0.01

Fitted without provider calls from the D1 reports (arms A2, A3 and D, eight runs, release `5238403`) and from the local
answer run (arm A3, release `191a285`), with `scripts/testing/threshold-calibration.sh`. The D1 release did not log
the first score of questions searched again, so 272 of its 1600 answers are left out; the local run logs all of them.

| Source | On test | Uncovered questions that skip the model check | Answered questions cut off | Checks saved |
|---|---|---|---|---|
| Local run, 104 test questions | fitted 1.000 / 0.376 | 0 | 0 | 18 |
| | configured 0.5 / 0.01 | 40 | 0 | 82 |
| D1, 724 test answers | fitted 1.000 / 0.376 | 0 | 0 | 50 |
| | configured 0.5 / 0.01 | 320 | 0 | 656 |

The D1 rows repeat the same questions over eight runs, so they are not 724 independent observations.

- **Reading:** the score ranges overlap completely. A question about a fact missing from the right document scores as
  high as an answerable one, so no upper threshold separates them; the fit gives up and sends everything to the model
  check. The reranker score measures topic, not whether the answer is there.
- **Decision:** keep 0.5 / 0.01. `lower` 0.376 fits only this synthetic set: on 2026-12-19 a correctly answered
  French question on an English document scored 0.026 and would be cut off. `upper` 1.0 means a model check on nearly
  every question; whether that prevents wrong answers has not been measured. Skipping the check is not itself a wrong
  answer, because the answer model and the grounding check can still refuse.
