# Paid evaluation ablation

The ablation suite answers the Transferarbeit's RQ1: what each stage of the pipeline adds, one change at a time, on
the same questions. It is exploratory: its reports apply no pass mark and it does not alter production defaults.

Every arm answers the questions of the `corrective-live` datasets (corrective, multilingual, hard retrieval and
injection, `CorrectiveEvaluation.DATASETS`) plus `golden/ablation-hard-grounding-v1.json`
(`AblationEvaluation.DATASETS`) with `noCache`, so no earlier answer can stand in for this arm's. The hard set is asked
by the ablation only: on the `corrective-live` sets alone every arm scored 36 of 36 on 2026-12-23 and no first answer
was rejected, so they could not separate the arms. It adds conflicting policy versions, values derived from stated
facts, false premises, multi-hop questions, an answer deep in a long document next to a near-identical distractor,
short but hard questions, a long comparison, cross-language questions and near-miss questions that must be refused.

Each run writes `tests/rag-evaluation/target/ablation-<arm>-report.json` with the per-question outcomes (including
`groundingRetry`: null, `ACCEPTED` or `REJECTED`), p50/p95 latency, the number of grounding retries and the usage run
id. Arm R differs from A3 only where a retry runs, so read A3 → R together with the retry counts.

## Arms

Arm selection is restricted to an evaluation deployment. Leave `RAG_EVALUATION_ABLATION_ENABLED=false` in ordinary
deployments. For an authorized evaluation deployment, set it to `true` and select exactly one
`RAG_EVALUATION_ABLATION_ARM`. The grounding check itself is never switched off.

| Arm | Configuration |
| --- | --- |
| A0 | Hybrid search and reranking only: no neighbouring passages, no per-document cap, no broad-question widening, no corrective second search, no grounding retry. |
| A1 | A0 plus neighbouring passages, per-document diversity and broad-question widening (the configured values). |
| A2 | A1 plus the corrective grader and second search. |
| A3 | A2 plus the grounding retry: the production defaults. |
| A4 | The planning agent (`/api/agent/query`) with the configured defaults. |
| H | Side arm of A3: model-written hypothetical passages for the dense search (HyDE); keyword search and reranking keep the real question. |
| R | Side arm of A3: the retry asks for word-for-word supporting quotes first, then answers from them only. |
| D | Side arm of A3: the difficulty router (`rag.router`, heuristic classifier unless configured otherwise) picks FAST, BALANCED or DEEP for each question instead of BALANCED. Every other arm runs with the router off. |

A0–A3 and the side arms use `/api/query`. Before indexing, the runner checks that the deployment reports the same
active arm (`/api/pipeline-info`).

## Running

For each arm: set `RAG_EVALUATION_ABLATION_ENABLED=true` and `RAG_EVALUATION_ABLATION_ARM=<arm>` in the evaluation
deployment and restart it, then run

```sh
RAG_CONFIRM_PAID_EVALUATION=YES RAG_LIVE_SUITES=ablation-live sh scripts/testing/live-gate.sh
```

against it. The suite makes paid model calls and does not deploy, tear down or switch a deployment. When the arms have
run, compare them (no provider calls):

```sh
sh scripts/testing/ablation-compare.sh
```

It writes `ablation-comparison.json` and `ablation-comparison.md` next to the reports: per arm the correct answers,
abstention precision, p50/p95 latency, cost and calls (from `tests/results/usage/<run>-ablation-live.json`), and for
A0→A1, A1→A2, A2→A3, A3→A4, A3→H, A3→R, A3→D and A0→A3 the paired counts with an exact two-sided McNemar p-value. Report
every number with its conditions (date, deployment, models, corpus).
