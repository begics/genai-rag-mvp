# Paid evaluation ablation

The ablation suite is exploratory; its report is not a corrective-RAG pass threshold and does not alter the production defaults. It reuses `corrective-grounding-v1.json` (the same synthetic documents and questions) and writes one `target/ablation-Ax-report.json` per selected arm. Arm A4 uses the existing `/api/agent/query` path; A0–A3 use `/api/query`.

Arm selection is deliberately restricted to an evaluation deployment. Leave `RAG_EVALUATION_ABLATION_ENABLED=false` in ordinary deployments. For an authorized evaluation deployment, set it to `true` and select exactly one `RAG_EVALUATION_ABLATION_ARM` for each run:

| Arm | Configuration |
| --- | --- |
| A0 | Hybrid RAG baseline: corrective retrieval and grounding retry off. |
| A1 | A0 plus model-generated hypothetical text for dense embeddings; the real query remains the keyword-search and reranking text. |
| A2 | Hybrid RAG with corrective retrieval on and grounding retry off. |
| A3 | Hybrid RAG with grounding retry on and corrective retrieval off. |
| A4 | Existing agent API path, with configured corrective and grounding defaults. |

Run only the selected arm, for example with `RAG_EVALUATION_ABLATION_ENABLED=true`, `RAG_EVALUATION_ABLATION_ARM=A1`, `RAG_LIVE_SUITES=ablation-live`, and `RAG_CONFIRM_PAID_EVALUATION=YES`, then invoke `scripts/testing/live-gate.sh` against the already-running evaluation deployment. Before indexing fixtures, the runner checks that the deployment reports the same active arm. This suite makes paid model calls; the consent variable is required, and it does not deploy, tear down, or switch an application deployment. Repeat on the same corpus/questions with each selected arm and retain the per-arm reports for comparison.