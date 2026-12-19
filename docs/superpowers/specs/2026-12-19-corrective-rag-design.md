# Corrective RAG design

**Status:** decisions taken 2026-12-19 (approach B, both modes, on by default). Plan:
`docs/superpowers/plans/2026-12-19-corrective-rag.md`.

## Why

Today a question is searched once, the top passages go straight to the answer model, and only the finished answer is
checked (grounding verifier). Weak retrieval therefore costs a full answer call and ends in an abstention
(`NO_EVIDENCE` or `UNGROUNDED`) with no second attempt, and irrelevant passages dilute the context and the citations.
Corrective RAG grades the evidence **before** generation and corrects course when it does not fit the question.

## Goals

- Grade retrieved passages before generation; drop irrelevant ones.
- When the evidence is weak, rewrite the query and search the workspace once more.
- When the workspace does not cover the question, say what is missing and, for accounts that may import papers,
  suggest open-access papers that may cover it (never answer from them).
- Works for direct questions (Ask) and Agent mode. On by default.
- Visible to the user: what was checked, whether it searched again and why.

## Non-goals

- General web search or answering from material outside the workspace (approach C, rejected: new data egress,
  licence and prompt-injection risk, unreviewed sources).
- Sentence-level trimming of passages ("strips"). Whole passages are kept so citations, source cards and "Show in
  context" keep working; trimming may come later behind a setting.
- More than one correction round.

## Approaches considered

- **A. Workspace-only corrective loop.** Grade, filter, rewrite, re-search, answer or abstain with a reason.
- **B. A plus scholarly suggestions (chosen).** When the workspace has nothing, search arXiv metadata and suggest
  papers to import into the Library; the existing import (licence-checked) does the rest.
- **C. Original CRAG with web search.** Rejected (see non-goals).

## Design

### Retrieval evaluator

`RetrievalEvaluator.assess(question, passages) -> Assessment(verdict, grades, missing)`.

- Passage grade: `RELEVANT`, `PARTIAL`, `IRRELEVANT`. Verdict: `CORRECT` (at least one relevant), `AMBIGUOUS`
  (only partial), `INCORRECT` (nothing usable). `missing` is a short model-written phrase of what the evidence
  lacks (untrusted text; shown as text only).
- Two tiers:
  1. **Reranker scores** (already on every passage after reranking): top score at or above `upper` is `CORRECT`
     without a model call (passages below `lower` are dropped); top score below `lower` is `INCORRECT`.
  2. **LLM grader** only in between, one batched structured-output call (same pattern and strictness as
     `InfomaniakGroundingVerifier`), using the grounding model.
- Scores are only trusted from a real reranker; without one (deterministic or disabled reranking) every result goes
  to the grader, and without a grader the evaluator passes results through as `CORRECT` (today's behaviour).
- `upper` and `lower` are calibrated per rerank model on the golden sets (task 1); the defaults are recorded in the
  calibration report.

### Corrective loop

`CorrectiveRetriever` wraps `HybridRetriever` (so both Ask and Agent mode use it):

1. Retrieve and assess.
2. `CORRECT`: drop `IRRELEVANT` passages (keep at least one) and continue.
3. `AMBIGUOUS` or `INCORRECT`: the planner model rewrites the search (`QueryRewriter`, at most 3 queries, told what
   the first search lacked), the workspace is searched again with a larger candidate pool (double, at most 100),
   candidates are merged with the first round, reranked and assessed again.
4. After the round: `CORRECT` or `AMBIGUOUS` continue with the relevant and partial passages; `INCORRECT` ends as
   `NO_EVIDENCE` with the `missing` reason.

### Scholarly suggestions (approach B)

- Only when the final verdict is `INCORRECT`, scholarly import is enabled, and the caller has full access (only they
  may import).
- Searches the arXiv search API with the **rewritten keyword query**, never the raw question, through the existing
  `SafeHttpFetcher` and arXiv request spacing; at most 5 results, 5 s budget; any failure means no suggestions,
  never a failed answer.
- The response lists title, authors, year and arXiv id. The Ask page shows "Not in your documents. Papers that may
  cover it" with an "Import to Library" button that calls the existing import (which checks the licence). Nothing is
  answered from a suggestion.

### What the user sees

- Execution metadata gains `retrieval`: verdict, whether it searched again, the rewritten queries, `missing`, and
  suggestions.
- Agent mode gains steps "Check evidence" and "Search again with: …".
- Ask's "Checked against…" line adds "Searched again because the first results did not match" when it corrected,
  and the abstention names what was missing.

### Limits, settings, observability

- `rag.corrective.enabled=true`, `rag.corrective.grader-enabled=true`, `rag.corrective.max-rounds=1`,
  `rag.corrective.score.upper` and `.lower` (calibrated), `rag.corrective.suggestions-enabled=true` (still gated by
  scholarly import and full access).
- Extra provider calls go through `ProviderCallLimiter` and the usage budget.
- Metrics `rag.crag.assessment{verdict}`, `rag.crag.corrections`, `rag.crag.rescued`; the diagnostics record
  (schema 4) stores grades, verdicts and rewritten queries.
- The answer cache stays correct: its key already covers the final passages.

### Cost

Good first search: nothing extra, or one grader call in the ambiguous band. Correction: one rewrite call, one extra
search and rerank, possibly a second grader call (about 2–6 s, only on hard questions). Grading first should also
avoid some answer-plus-grounding calls that end in `UNGROUNDED` today.

## Calls I made (change any)

- Suggestions only for full-access accounts, because only they may import papers.
- arXiv receives the rewritten keyword query, not the question; the Ask page says what was searched.
- One correction round; whole-passage filtering only.
- Grader uses the grounding model (already configured and budgeted), rewriter uses the planner model.

## Left to the builder

Exact prompts and JSON schemas (pattern of the grounding verifier), the merge order of first- and second-round
candidates, and copy wording within the rules above.
