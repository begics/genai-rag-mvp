# Documentation index

Start with the [project README](../README.md) for setup and the feature overview, and the [HOWTO](HOWTO.md) for
the common tasks of users, MCP integrators and operators. [HANDOFF](../HANDOFF.md) records what is deployed where.

## Using and integrating

| Document | What it covers |
|---|---|
| [Customer journey](customer-journey.md) | [Printable guide](customer-guide.pdf), [offline presentation](walkthrough.html), architecture and research decisions. |
| [Outcome scorecard](pilot-metrics.md) | Compare reviewed task pairs, failure counts, time and known cost. |
| [HOWTO](HOWTO.md) | Step by step: adding documents, asking, checking sources, catalogs; connecting an MCP client; deploying, checking and recovering. |
| [Use cases](use-cases.md) | Every use case and the tests that fail if it breaks. |
| [Use case specifications](use-case-specifications.md) | The main use cases in UC format: actor, preconditions, main flow, extensions. |
| [Business use cases](business-use-cases.md) | What the application is for, and its limits. |

## How it works

| Document | What it covers |
|---|---|
| [Architecture](architecture.md) | Services, modules, trust boundary, the RAG pipeline and deployment topology; [diagram source](architecture-current.puml). |
| [Document screening and review](document-screening-and-review.md) | Malware scan, AI screening and human approval before indexing. |
| [Corrective retrieval](corrective-rag-calibration.md) | How retrieved passages are checked and searched again, and how the thresholds were calibrated. |
| [Erasure and audit trail](erasure-and-audit.md) | What deleting a file removes from each store, and the hash-chained audit trail. |
| [Local models](local-rag-models.md) | The opt-in local OpenAI-compatible chat and embedding provider. |
| [RAG cost profile](rag-cost-profile.md) | Which provider calls a question makes and what is measured about their cost. |
| [API audit](api-audit.md) | Read-only audit of the API surface (2026-12-18). |

## Operating and testing

| Document | What it covers |
|---|---|
| [Operations](operations.md) | Release and recovery checklists, backups and restore rehearsal. |
| [Test plan](test-plan.md) | Test levels, the environment gates and the paid live suites. |
| [Evaluation ablation](evaluation-ablation.md) | The paid pipeline ablation (arms A0–A4, H, R, D), repeated runs and the comparison. |
| [Evaluation results, 2026-12-23](evaluation-results-2026-12-23.md) | Live fairness and ablation results with their conditions and caveats. |
| [Evaluation results, 25 December](evaluation-results-2026-12-25.md) | Ablation on the grounding set and a local answer model. |
| [Evaluation results, 26 December](evaluation-results-2026-12-26.md) | Router on hard questions, replaced versions, the cheaper check, fairness and injection. |
| [RQ4 draft](rq4-draft.md) | Re-scoped fourth research question for the thesis advisor; not agreed yet. |
| [Test results history](test-results-history.md) | Earlier test and evaluation observations; not current status. |
| [Accessibility findings](accessibility-findings.md) | Measured accessibility checks of the web client. |

## Plans, designs and history

These record decisions and their reasons at the time; the code and the documents above describe the current state.

| Document | What it covers |
|---|---|
| [Thesis prerequisites (P1–P10)](superpowers/specs/2026-12-21-reanalysis-course-coverage-and-thesis-proposals.md) | Course coverage, thesis proposals and the status of each prerequisite. |
| [Design specs](superpowers/specs/) and [implementation plans](superpowers/plans/) | Answer evidence, live progress, client redesign, catalog search, corrective RAG, agent parity, conversation quality. |
| [Optimization plan](optimization-plan.md), [round 2](optimization-plan-2.md), [report](optimization-report.md) | Optimization work across clients, API and pipeline, and its validation. |
| [Optimization plan, round 3](optimization-plan-3.md) | The current proposal: verified defects, security and operations, UX, thesis evidence, performance, tests and refactors, ranked with a pre-mortem, 80/20 and a decision matrix. |
| [GUI audit](gui-audit.md), [frontend baseline](frontend-baseline.md), [redesign brief](gui-redesign-brief.md) | Audits and the brief that led to the redesigned client (both clients existed then). |
| [Open-corpus RAG plan](open-corpus-rag-plan.md) | The plan for open-corpus delivery. |
| [Earlier handoff](history/handoff-2026-12-07.md) | The handoff of 2026-12-07. |
| [Evaluation and cleanup guarantees](FOR-SLaven.md) | Why evaluation and cleanup need different guarantees. |
