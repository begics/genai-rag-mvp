# Corrective RAG Implementation Plan

**Goal:** grade retrieved evidence before generation, search again once when it does not fit, and suggest papers when
the workspace does not cover the question.

**Architecture:** a `CorrectiveRetriever` decorates `HybridRetriever`; a two-tier `RetrievalEvaluator` (reranker
scores, then an LLM grader) decides; a `QueryRewriter` on the planner model drives the second search; an arXiv
search client produces suggestions for full-access callers. Results travel in `RetrievalResult` and
`ExecutionMetadata` to both Ask and Agent mode.

**Tech stack:** Java 27, Spring Boot 4.x, Jackson 3, JUnit/Testcontainers, Playwright for Java, existing
Infomaniak structured-output client.

**Spec:** `docs/superpowers/specs/2026-12-19-corrective-rag-design.md`

## Global constraints

- On by default: `rag.corrective.enabled=true`.
- At most one correction round; at most 3 rewritten queries; candidate pool at most 100.
- Never answer from suggestions; suggestions only for full-access callers with scholarly import enabled.
- arXiv receives the rewritten keyword query, never the raw question.
- Model output (grades, `missing`, queries) is untrusted: strict JSON, rendered as text only.
- Every new provider call goes through `ProviderCallLimiter` and usage recording.

## Review focus

1. A grader or rewriter failure must degrade to today's behaviour, not fail the question.
2. Filtering must keep at least one passage on `CORRECT`, and citation numbers must match the passages shown.
3. Offline provider (deterministic models) must keep working with no grader and no real reranker scores.
4. A cached answer must not hide a changed retrieval verdict (cache key covers final passages).
5. arXiv slow or down: no suggestions within 5 s, answer unaffected.

---

### Task 1: Measure and calibrate

**Files:** `tests/rag-evaluation` golden data and evaluation classes.

- [ ] Add three question sets to the golden corpus: paraphrased (wording differs from the documents),
  out-of-corpus (unanswerable), multi-part.
- [ ] Record per question: reranker top score, outcome, abstention correctness. Report rescue rate, wrong-correction
  rate, abstention precision, extra latency and cost.
- [ ] Calibration report (`docs/corrective-rag-calibration.md`): `upper`/`lower` per rerank model from the score
  distributions of answerable vs unanswerable questions. Offline run uses deterministic models; the paid run is the
  owner's.

### Task 2: Retrieval evaluator

**Files:** create `retrieval/RetrievalEvaluator.java`, `retrieval/ScoreTieredEvaluator.java`,
`model/InfomaniakRetrievalGrader.java`; deterministic version in `model/DeterministicModels.java`.

**Interfaces:** `Assessment assess(String question, List<RetrievedChunk> chunks)`;
`record Assessment(Verdict verdict, List<Grade> grades, String missing)`; `enum Verdict {CORRECT, AMBIGUOUS,
INCORRECT}`; `enum Grade {RELEVANT, PARTIAL, IRRELEVANT}`.

- [ ] Tests: score above `upper` gives `CORRECT` with no grader call; below `lower` gives `INCORRECT`; in-band calls
  the grader once for all passages; grader JSON strictness (duplicate keys, extra fields, wrong count) rejected;
  grader failure passes through as `CORRECT`; no real reranker means grader only.

### Task 3: Query rewriter

**Files:** create `model/QueryRewriter.java` (+ Infomaniak and offline implementations).

**Interfaces:** `List<String> rewrite(String question, List<String> previousQueries, String missing)`.

- [ ] Tests: 1–3 usable queries (reuse `AgentPlanner.isUsableSearchQuery`), duplicates of previous queries removed,
  failure returns an empty list (no second search).

### Task 4: Corrective retriever and response metadata

**Files:** create `retrieval/CorrectiveRetriever.java`; modify `RetrievalResult`, `RagService`,
`QueryCoordinator` (agent steps), `ApiModels.ExecutionMetadata` (+`retrieval`), `GroundedGenerator` diagnostics
(schema 4), configuration properties, metrics.

- [ ] Tests: `CORRECT` filters and keeps at least one; `INCORRECT` triggers one rewrite and one larger search, merged
  and reranked; still `INCORRECT` ends as `NO_EVIDENCE` with `missing`; disabled setting is today's behaviour;
  agent steps "Check evidence" / "Search again with: …"; metrics and diagnostics recorded; API contract test.

### Task 5: Scholarly suggestions

**Files:** create `preparation/scholarly/ArxivSearchClient.java`; wire into `CorrectiveRetriever` result or
`RagService`; access check via the existing full-access authority.

- [ ] Tests: only on final `INCORRECT`, only for full access, only when scholarly import is enabled; sends the
  rewritten query; 5 results max; timeout and errors yield none; Atom parsing hardened like the OAI parser.

### Task 6: Ask page

**Files:** `frontend-service/public/answer-evidence.js`, `assistant-answers.js`, `assistant.css`; browser tests.

- [ ] Tests: "Searched again…" line when corrected; abstention shows what was missing as text; suggestions card with
  "Import to Library" calling the existing import endpoint; no card for non-full-access users; Agent steps render.

### Task 7: Verification and rollout

- [ ] Mutation checks, full verify, frontend and load lanes, docs (README, rag-service README, optimization report),
  merge, push, CI, deploy (both environments, owner's go-ahead), calibration numbers from the owner's paid run.
