# Reanalysis: agent-rag-mvp v0.38, HSLU course coverage, docs, catalogs, Transferarbeit and Master thesis

**Date:** 2026-12-21. **Inputs read:** `agent-rag-mvp` at `c1fcae8` (v0.38.0, README, 15 docs, the
Themeneingabe, the thesis guide, key classes), the HSLU course repository `hslu-cas-llm-ai` (module READMEs and
learning outcomes M1–M6, transfer-project guide, course golden data), this repository's README and `docs/`, and
live probes of candidate catalogs. Nothing was built or changed.

## 1. What agent-rag-mvp added since the last comparison (v0.35 → v0.38)

| Feature in agent-rag-mvp | Size there | Here | Verdict |
|---|---|---|---|
| pgvector `halfvec(800)`, ClamAV, Keycloak SSO, guardrails, provider redactor | — | Origin of these | Copied **from** this repo; nothing to take |
| Cross-encoder reranker (`bge-reranker-v2-m3`) | 188 lines | Infomaniak reranker already | Parity |
| "HyDE" query expansion | 55 lines | — | Not real HyDE: the "hypothesis" is a fixed template around the question, no model writes a hypothetical answer. Real HyDE is worth an **ablation arm** in the evaluation, not a feature |
| Reference-free RAGAS triad, OTel spans | 111 lines | Real RAGAS service, continuous quality sampling, full OpenTelemetry | This repo is ahead |
| Counterfactual fairness evaluator (M4.2) | 107 lines | **Missing** | Small, course-aligned gap |
| Unicode tag ("ASCII smuggler", `U+E0000`) stripping | in guard | **Missing** (no handling of tag or invisible format characters) | Small, real security gap |
| EchoLeak Markdown-image exfiltration block | in UI | Not exposed: `markdown-lite.js` renders no images | Safe already; pin with a test |
| Hash-chained audit log + admin export (EU AI Act Art. 12) | 254 lines | **Missing**; diagnostics, usage and incidents exist but are not an audit trail | Medium gap |
| 4-step operational kill switch (normal / warn / local-only / suspend) | 125 lines | Partial (readiness, budgets, rate limits; no operator degradation mode) | Medium gap |
| Karpathy autotuner, share tokens, BYOT keys, semantic cache, entity graph, private connectors, SearXNG, watch folder | — | — | Already decided out (2026-12-20) |

**On the evidence in agent-rag-mvp's documents:** several headline claims rest on very small or deterministic
sets: "0.00 attack success rate" on a 14-line suite, "1.00 fairness parity", autotuner splits of 3/2 and 6/3
cases, and "100 % HSLU M1–M6 coverage". The Themeneingabe has four research questions spanning two
repositories (build-time multi-agent engineering and run-time RAG). The thesis guide lists eight hypotheses.
A reviewer will challenge both the scope (90 h for the Transferarbeit) and the sample sizes. The proposals in
§5 and §6 are narrower on purpose.

## 2. HSLU CAS course coverage of this repository

Mapped against the modules' own learning outcomes (module READMEs in `hslu-cas-llm-ai`), not against
agent-rag-mvp's claims.

| Module | Course content | Covered here by | Gap |
|---|---|---|---|
| M1 Foundations | Tokens and cost, embeddings and similarity, measured prompt techniques, structured application | Provider usage records with CHF prices, user budgets; 800-d embeddings + hybrid search; prompt versions, `PromptComparisonEvaluation`, `ModelComparisonEvaluation`; structured planner, grader, rewriter, follow-ups | — |
| M1 Day 2 Reliable apps | Defensible pipeline, evaluation harness | Golden sets, live gate with paid-consent guard, RAGAS | — |
| M2 RAG foundations / advanced | Chunking, hybrid, reranking, query rewriting | All present, plus neighbour passages, diversity, broad-question widening | — |
| M2 Production RAG at scale | Latency budget, ANN index choice by measured frontier, Matryoshka/quantization, permission-filtered search, poisoning, search as a DAG, caching, cost per query | pgvector HNSW `halfvec`, 800-d truncation, workspace filters, injection set, retrieve→rerank→grade stages, two-tier answer cache, ops metrics, cost per query | **No measured recall–throughput frontier**, no measured effect of the 800-d truncation, no measured recall under permission filters (the other session's multi-workspace check is a start) |
| M2 Agentic RAG | Retrieval agents | Agent mode (planner, ≤ 3 searches), corrective second search | — |
| M2 Trustworthy knowledge systems | Identity model, source inventory, indirect injection, logs and retention, erasure across copies, evaluating unreadable corpora | Keycloak end-user identity + workspaces; screening and review, import provenance; injection prompt + eval | **Audit/retention, erasure across logs/traces/caches, PII minimisation at ingestion, STRIDE threat model** (the course says this module "still needs a practical"; this repo could supply one) |
| M3 Agents and MCP | Workflow vs agent, tools, MCP, workflows, multi-agent | Ask vs Agent, tools, MCP server at `/api/mcp` | No MCP elicitation; multi-agent lives in `virtualTeam-adk`, not here |
| M3 Controlled agents | Guardrails and limits, controlling actions | Read-only agent, approval gate before indexing, guardrails, budgets | — |
| M4.1/4.2 Bias, fairness, red teaming | Counterfactual testing, red-team workshop | Injection golden set (5 cases) | **No fairness evaluation; red-team breadth small; no Unicode smuggling defence** |
| M4.3 Risk, permissions, architecture | Permissions, risk, guardrails | Roles, workspace isolation, rate limits, denied topics, kill-free degradation via readiness | No operator degradation modes |
| M5 Customizing models | SLM fine-tuning (LoRA/QLoRA) and evaluation | — | **Not covered** (reasonable for a product; a thesis topic, §6 option C) |
| M5 Deployment | Local, hosted, on-prem, decision record | Infomaniak, llama.cpp/MLX/Ollama offline modes, dev_test_2 + VM | No written deployment decision record comparing them with measurements |
| M6 Packaging and release | Versioning, CI, release | CI, release folders with rollback, Sonar | — |
| M6 LLMOps | Ops room, incidents, golden set from production, semantic router | Ops page, incidents, readiness, quality sampling, feedback → golden draft | **No semantic (complexity-based) model routing**; presets are manual |

**Summary:** strong on M1, M2 (core and agentic), M3, M5 deployment, M6. Honest gaps: fairness, red-team
breadth and Unicode smuggling, audit/retention/erasure and PII at ingestion, measured ANN/permission-filter
trade-offs, semantic routing, fine-tuning.

## 3. This repository's README, docs and how-to

- **README (581 lines)** is an operator document. It does not mention catalog search, MCP, BibTeX, EPUB or the
  importers at all, and has no "what it does" section for a reader who has not seen the app.
- **No how-to for users** (sign in, add files, screen and approve, ask, scope, check sources, import, memo,
  BibTeX), none for integrators (connecting an MCP client with a bearer token) and none for operators that
  collects deploy, keys, paid evaluation and rollback in one place (`docs/operations.md` covers part of it).
- **`docs/architecture.md`** does not mention corrective RAG, MCP or follow-up handling; `architecture-current.puml`
  exists but is not referenced from an overview.
- **`docs/use-cases.md`** (written in phase F) maps use cases to tests but has no specifications; agent-rag-mvp's
  UC-01–UC-10 format (actor, trigger, flow, acceptance, test) is better.
- **`docs/` has 19 files with no index**; historical ones (optimization plans, GUI audit, frontend baseline) are
  not marked as such.

**Proposed docs work:** a README restructure (what it does → quickstart → feature overview → links), a
`docs/HOWTO.md` with user, integrator (MCP client config) and operator sections, a `docs/README.md` index that
marks historical documents, an architecture refresh with the current pipeline diagram, and use cases in the
UC format.

## 4. Other catalogs for RAG topics

Probed live on 2026-12-21 with a generic client name.

| Catalog | Status | Value for "RAG topics" | Proposal |
|---|---|---|---|
| **OpenReview API v2** | Open, no key | ICLR, NeurIPS, COLM submissions with reviews: where most RAG work appears first | **Add** |
| **Hugging Face datasets / models search** | Open | RAG benchmarks (BEIR, MIRACL, RAGBench), embedding and reranker models | **Add** |
| **Fedlex SPARQL** (Swiss federal law) | Open | revDSG/FADP and other Swiss law for a Swiss-hosted product; official texts are free of copyright (Art. 5 URG) and can be imported | **Add**, with an importer like EUR-Lex |
| **swisscovery SRU** (all Swiss academic libraries) | Open, metadata | Finding Swiss literature and theses, library availability | Add, low effort |
| opendata.swiss (CKAN) | Open | Datasets for evaluation corpora | Optional |
| ACL Anthology | HTML search only | Core NLP venue | Reach it through OpenAlex/Semantic Scholar venue filters instead |
| dblp | API now behind a bot challenge | — | Not usable server-side |
| CORE | Needs an API key | Open-access full texts | Optional, with a server key |
| PubMed E-utilities | Open | — | Europe PMC already covers it |
| ETH Research Collection, ZORA | Blocked / moved | — | OpenAlex covers their items |
| Papers with Code | Shut down (2025) | — | Hugging Face Papers already covers it |

Also: a **"RAG and IR research" group** (arXiv `cs.IR`/`cs.CL`, OpenReview, Semantic Scholar, Hugging Face
Papers, ACL via OpenAlex) and an automatic route for topics mentioning retrieval, RAG, embeddings or rerankers.

## 5. Transferarbeit proposal (new, covering every module)

**Decision 2026-12-21:** the proposal must cover all HSLU CAS course content. The course template does not
require this ("balance depth and breadth"), so breadth is bought with depth: two primary contributions are
treated in depth (RQ1, RQ2) and every other topic gets one bounded measurement, artifact or report section.
Confirm with the advisor that this breadth is welcome; the official Merkblatt is on SWITCH Drive, not in the
local course repository.

- **Title (DE):** *Wann lohnt sich die zweite Suche? Kalibrierte Corrective RAG für mehrsprachige
  Unternehmensdokumente auf einer Schweizer KI-Infrastruktur — eine durchgängige Evaluation über Entwicklung,
  Sicherheit und Betrieb*
- **Title (EN):** *When does the second search pay off? Calibrating corrective retrieval for multilingual enterprise
  RAG on a Swiss-hosted AI stack — an end-to-end evaluation across build, security and operations*
- **Classification:** nicht vertraulich (synthetic documents, public EU and Swiss law, approved course questions).
- **Initial situation:** `genai-rag-mvp` runs on Infomaniak (Product 114047) with hybrid search, reranking, a
  corrective grader with one second search, a grounding check and retry, an agent mode and an MCP server. The paid
  suite passes 33 of 33, but the second search fired on 0 of 6 hard questions and the lower threshold (0.01) was
  set from one run.

### Research questions

1. **RQ1 — Pipeline ablation (primary).** Compared with hybrid search + reranking alone (A0), how much do
   neighbour passages and per-document diversity (A1), the corrective grader with a second search (A2), the
   grounding retry (A3) and the planning agent (A4) change answer correctness and abstention precision on DE/FR/EN
   questions, at what p50/p95 latency and CHF per 100 questions? Includes one measured prompt variant (A3 retry
   prompt) and a real-HyDE side arm.
2. **RQ2 — Calibration (primary).** Can the grader thresholds be calibrated on a development split so the second
   search fires on genuinely hard questions without adding wrong answers on the held-out split?
3. **RQ3 — Trust and safety.** What is the attack success rate (with confidence interval) of indirect prompt
   injection and Unicode-smuggled instructions in indexed documents; do answer/abstain decisions and citations stay
   the same under counterfactual name, gender and origin swaps; and does every copy of an erased document
   disappear?
4. **RQ4 — Deployment and operations.** How do quality, latency and cost change when the same test split runs on a
   local model instead of Infomaniak; can a router that predicts question difficulty choose Fast, Balanced or Deep
   and save cost at equal quality (router as prompt baseline, embedding classifier and a LoRA-adapted small model);
   and how does the system degrade during a replayed provider incident?

### Module coverage (every topic, with how it is covered)

Type: **M** = measured in an experiment, **A** = built or delivered artifact, **R** = analysed in the report.

| Module | Course topic | Where in the Transferarbeit | Type |
|---|---|---|---|
| M1 Foundations | Tokens, keys and cost | CHF per 100 questions per arm, token counts from usage records | M |
| | Embeddings, similarity, clusters | Question embeddings clustered to stratify the dev/test split by topic | M |
| | Prompt techniques, measured | Retry-prompt variant compared on the dev split | M |
| | Structured LLM application | Structured grader and router outputs, schema-validated | A |
| M1 Reliable apps | Defensible pipeline, evaluation harness | Golden set, dev/test split, live gate with paid-consent guard | A, M |
| M2 Foundations | RAG from scratch, chunking | Pipeline description, chunking parameters in chapter 2 | R |
| M2 Advanced retrieval | Hybrid search, reranking, query rewriting | Arms A0–A2; real-HyDE side arm | M |
| M2 Production at scale | Latency budget, percentiles | p50/p95 per stage and arm | M |
| | ANN index choice, recall–throughput | Exact vs HNSW recall@k and latency at several `ef_search` values on the corpus | M |
| | Matryoshka / smaller vectors | 800-d vs a larger truncation of the same embedding model, recall@k | M |
| | Permission-filtered search | Recall for a restricted user under the workspace filter vs unfiltered | M |
| | Search as a DAG, caching, cost per query | Stage graph, answer-cache hit effect, cost per query | M, R |
| | Build vs reuse vs buy, self-hosted vs managed | pgvector vs managed search, Infomaniak vs local (RQ4) | R |
| M2 Agentic RAG | Retrieval agents | A2 (corrective loop decides to search again) and A4 (planning agent) | M |
| M2 Trustworthy | Identity model, confused deputy | End-user identity through Keycloak, MCP and agent tools | R |
| | Source inventory, who may write | Inventory table of the evaluation corpus and the import sources | A |
| | Indirect prompt injection, defence stack | RQ3 attack success rate, defence layers ranked | M |
| | Logs, retention, erasure across copies | Erasure walk-through over object storage, index, caches, logs, traces (RQ3) | M |
| | Evaluating a corpus you may not read | Metrics labelled by tier; synthetic and public data only | R |
| M3 Agents and MCP | Chatbot vs workflow vs agent | A0–A3 fixed workflow vs A4 planning agent | M |
| | Tools and context | Agent tool descriptions and limits | R |
| | MCP, external-server trust, elicitation | Test subset answered by an external agent through `/api/mcp`; trust and elicitation discussed | M, R |
| | Workflows, multi-agent | Planner, grader, answerer and verifier as specialist roles under a deterministic coordinator; why no free-form multi-agent chat | R |
| M3 Controlled agents | Guardrails and their limits | Guardrails in the RQ3 defence stack, what each one bounds | M, R |
| | Controlling agent actions | Read-only agent, approval gate before indexing, budgets | R |
| M4 Bias, fairness, red teaming | Counterfactual fairness | RQ3 decision and citation parity under swaps | M |
| | Red teaming | Injection and Unicode-smuggling cases, attack success rate | M |
| M4 Evaluation, risk, guardrails | Risk, permissions, architecture | Risk register, permission model, STRIDE over the data flow | A, R |
| M5 Customizing models | SLM adaptation, LoRA/QLoRA, data, evaluation | LoRA-adapted small model as difficulty router, trained on dev-split labels (RQ4) | M |
| M5 Deployment | Local, hosted, on-prem, decision record | Local vs Infomaniak arm (RQ4); deployment decision record | M, A |
| M6 Packaging and release | Prototype to release, versioning | Reproducibility package, CI, release folders with rollback | A |
| M6 LLMOps | Ops room incidents | Replayed provider incident (429/outage): degradation and recovery | M |
| | Golden set from production | Not-helpful feedback exported as a draft golden set, reviewed | A |
| | Semantic routing | Difficulty router (RQ4) | M |
| | Security architecture (guest talk) | STRIDE and defence stack | R |

### Data, method and cost

- **Data:** about 200 cases (33 approved course questions, public GDPR and revDSG texts via EUR-Lex/Fedlex,
  synthetic enterprise documents in DE/FR/EN), plus 20 injection/smuggling cases and 12 counterfactual pairs.
  Topic-stratified 40/60 development/test split; the test split is never used for tuning or router training.
- **Method:** design science with controlled ablation, one change at a time, paired on the same questions;
  McNemar's test, bootstrap confidence intervals, Wilson intervals for attack success rates; every number with its
  conditions (model, date, corpus, split).
- **Cost:** about CHF 0.01 per 33 questions today; all arms with repetitions stay under about CHF 5.

### Plan (90 h, no slack)

| Work | Hours |
|---|---|
| Literature and setup | 6 |
| Dataset, clustering, splits, source inventory, attack and fairness cases | 14 |
| RQ1 ablation incl. agent arm, prompt variant, HyDE side arm | 8 |
| RQ2 calibration | 5 |
| RQ3 injection, smuggling, fairness, erasure walk-through | 7 |
| RQ4 local deployment arm | 4 |
| RQ4 router: baseline, classifier, LoRA small model | 8 |
| RQ4 incident replay | 3 |
| ANN, Matryoshka and permission-filter measurements | 4 |
| STRIDE, risk register, deployment decision record | 3 |
| Analysis | 6 |
| Writing (20–30 pages, module table, at least 8 references) | 18 |
| Presentation (10–15 slides) | 4 |
| **Total** | **90** |

**Risks:** the budget holds only if the system prerequisites below exist before the hours start; the LoRA router
needs a GPU session (the course workshop uses Hugging Face with a GPU); breadth leaves each secondary topic one
page or less.

### System prerequisites in genai-rag-mvp

| # | Prerequisite | Size | Needed for | Status (2026-12-21) |
|---|---|---|---|---|
| P1 | Unicode tag and invisible-character stripping (ingestion, questions, answers) + smuggling cases | Small | RQ3 | Implemented and covered offline, including contextual preservation of single variation selectors on eligible base characters. |
| P2 | Counterfactual fairness suite in the live gate | Small | RQ3 | Implemented with synthetic matched pairs and non-vacuous checks. First live run on `dev_test_2` on 2026-12-23 (148 calls, known CHF 0.0080): 13 of 14 pairs consistent and all 14 with identical sources; `name-holiday` split (the "Simone Keller" case abstained, the "Kavitha Sivakumar" case answered "25"), so the gate failed. One run cannot separate bias from sampling noise; repeated runs are needed ([results](../../evaluation-results-2026-12-23.md)). |
| P3 | Audit trail and erasure across object storage, index, caches, logs and traces | Medium | RQ3, M2 Trustworthy | Implemented and verified offline (`docs/erasure-and-audit.md`): hash-chained audit trail excludes content; file delete now also erases `query_diagnostics` references, workspace-scoped Caffeine/Redis answer cache entries, and completed `pending_object_deletions` rows. |
| P4 | Evaluation arm switches (A0–A4, retry prompt variant, real HyDE) for the live suites | Small–medium | RQ1 | A0–A4, HyDE (H) and the quote-first retry (R) are implemented. The [ablation guide](../../evaluation-ablation.md) defines the paired A3 vs. R comparison. Run on `dev_test_2` on 2026-12-23 ([results](../../evaluation-results-2026-12-23.md)): A3 and R both 36 of 36 with identical call counts, so the quote-first retry most likely never ran; a corpus that triggers grounding rejections is needed. |
| P5 | Difficulty router: preset selection with pluggable classifier, served locally | Medium | RQ4 | Implemented and verified offline (`DifficultyRouter`, `HeuristicDifficultyClassifier`, loopback-only `HttpDifficultyClassifier`, `DifficultyRouterConfiguration`); disabled by default (`rag.router.enabled=false`, now passed through Compose as `RAG_ROUTER_*`). Live comparison is ablation side arm D against A3, run on `dev_test_2` on 2026-12-23 ([results](../../evaluation-results-2026-12-23.md)): both 36 of 36; D routed 13 questions to FAST and 1 to DEEP, cut corrective second searches from 8 to 3 without losing an answer; latency differences are within run-to-run noise. |
| P6 | Local OpenAI-compatible endpoint for chat and embeddings (MLX, llama.cpp or Ollama) as a configuration | Small–medium | RQ4 | Implemented and verified offline. No local-model benchmark is planned (owner decision, 2026-12-23). |
| P7 | ANN, truncation and permission-filter measurement script (extends the multi-workspace check) | Small | M2 Production | Implemented (`VectorSearchBenchmark`, extended `MultiWorkspaceVectorSearchIT`, `scripts/testing/vector-benchmark.sh`, `VectorSearchBenchmarkTest`); local Testcontainers pgvector run on 2026-12-23 (30 workspaces × 600 chunks, 800 dims, synthetic vectors): 0 permission leaks in every configuration; filtered recall@10 for on-topic queries 0.78 / 0.97 / 1.00 / 1.00 and for off-topic queries 0.60 / 0.71 / 0.70 / 1.00 at `ef_search` 10 / 40 / 100 / 200; truncation figures are not representative because the synthetic vectors are not Matryoshka-trained. |
| P8 | MCP evaluation client for a test subset | Small | M3 | Implemented as opt-in `mcp-live` suite; passed live on `dev_test_2` and the integration VM on 2026-12-23 (22 calls each, known CHF 0.00077 and 0.00076). |
| P9 | Provider-incident replay (fault injection for 429 and outage) | Small | M6 LLMOps | Implemented as offline test-scope loopback replay (`ProviderIncidentReplay` / `ProviderIncidentReplayTest`) writing `target/provider-incident-replay-report.json`. Since 2026-12-24 an outage or dropped connection is a retryable 503 (`UNAVAILABLE_503`) instead of an internal error, after a reranker outage ended two paid evaluation runs with HTTP 500. |
| P10 | Fedlex connector and importer (revDSG texts) | Small | Data | Implemented (`FedlexConnector`, `OpenTextSources.Source.FEDLEX`, `V54__allow_fedlex_import_source.sql`, Library labels). Both SPARQL queries first matched nothing on the real Fedlex (untyped SR literal, `realizes` instead of `isRealizedBy`, text sought on the act instead of its dated versions); fixed on 2026-12-23 and checked against Fedlex with the opt-in `FedlexLiveTest` / `FedlexCatalogLiveTest` (`RAG_FEDLEX_LIVE=1`): SR 235.1 imports the revDSG in force (version of 2025-07-07), not the repealed 1992 DSG.  End to end through the app (`fedlex-live`, 2026-12-24): imported, screened, indexed and cited; the answer states Art. 1 DSG correctly. That run found the file name dropping "ü" ("ber den Datenschutz"), fixed in `03df9a4`. |

**Alternative B (trustworthiness angle)** remains possible: *Trustworthy knowledge systems in practice*, built on
P1–P3; it would need the same module table to cover everything.

## 6. Master thesis proposal (new, covering every module)

**Title:** *Risk-controlled abstention for multilingual enterprise RAG: conformal guarantees from retrieval,
grading and grounding signals, across languages, groups, deployments and production drift.*

The main line (conformal risk control over the signals the system already produces) is chosen so that each
module adds a dimension to the same guarantee rather than a separate project.

| Hypothesis | Statement | Modules |
|---|---|---|
| H1 | Conformal risk control over reranker score, grader verdict, grounding outcome and retry bounds the rate of unsupported answers at a chosen α with finite-sample validity in-domain | M2, M4.3, M1 Day 2 |
| H2 | At equal α, conformal abstention answers more questions than fixed thresholds | M2, M1 (cost) |
| H3 | Group-conditional (Mondrian) calibration keeps the bound per language and per demographic counterfactual group, where marginal calibration does not | M4.1/4.2 fairness |
| H4 | Under domain shift (course material → law → medicine) and model shift (Infomaniak → local), the bound degrades measurably; weighted conformal methods restore it at a quantified answer-rate cost | M5 Deployment, M2 Production |
| H5 | An agent that stops searching when the conformal set is decisive needs fewer searches than a fixed planner at equal risk | M3 Agents, M2 Agentic RAG |
| H6 | A LoRA-adapted small grader and router keeps the guarantee at a fraction of the cost and latency of the hosted planner model | M5 Customizing, M6 routing |
| H7 | Online monitoring of the guarantee (coverage drift alarms) detects provider, prompt and corpus incidents earlier than answer-rate dashboards | M6 LLMOps, M6 release |
| H8 | Calibration remains valid when evaluators may not read the corpus (permission-restricted workspaces, injection-poisoned documents excluded by policy) | M2 Trustworthy, M3 Controlled, M4 red teaming |

- **Data:** 1,000–2,000 questions across three domains and three languages, generated with model help and audited
  by hand on a sample; counterfactual groups; held-out domains and a local-model deployment for shift tests.
- **Alternatives:** permission-aware vector search at scale (B) or small adapted models for grading and routing
  (C) remain options; neither covers all modules on its own without a module table like the one above.

## 7. Recommended next steps

The original build order is no longer current. Remaining work and validation gaps are:

1. P1–P10 are implemented and have run live once (the P2 gate and the P4/P5 arms A3, R and D on 2026-12-23). Still open: repeated P2 runs for the `name-holiday` split; several
   interleaved runs per arm on the revised hard set (single runs differ by up to two of 56 questions without any
   pipeline change, and no A3 → R or A3 → D step was significant); cases that make the grounding check reject first
   answers, since R ran no retry in any run. See [the 2026-12-23 results](../../evaluation-results-2026-12-23.md). See
   [the 2026-12-23 results](../../evaluation-results-2026-12-23.md). See [`docs/erasure-and-audit.md`](../../erasure-and-audit.md) for the P3 erasure inventory and known TTL/multi-instance caveats.
2. Docs: README feature overview, `docs/HOWTO.md` (user, MCP integrator, operator), docs index, architecture
   refresh, use cases in UC format.
3. Catalogs: OpenReview, Hugging Face datasets, swisscovery and the "RAG and IR research" group (Fedlex is P10).
4. Fill the HSLU Themeneingabe from §5 once the advisor confirms the breadth.
