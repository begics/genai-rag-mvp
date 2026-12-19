# Conversation, answer quality and scoping: Implementation Plan

**Spec:** `docs/superpowers/specs/2026-12-20-conversation-quality-scoping-design.md`. Order: A, C, B.

## Phase A: conversation

### A1. Follow-up questions (server)
- `ApiModels.QueryRequest` and `AgentQueryRequest` gain `history` (list of `{question, answer}`, max 3, each field
  ≤ 2,000 chars) and `noCache` (boolean).
- New `model/QuestionRewriter` (+ Infomaniak structured implementation on the planner model, offline: identity).
- `RagService`/`QueryCoordinator`: when history is present, rewrite first; search and grounding use the standalone
  question; `ExecutionMetadata.standaloneQuestion`. `noCache` bypasses `RagQueryCache.answer` for that request.
- Tests: rewrite used for retrieval, original for the answer; failure falls back; limits enforced (400); cache
  bypass; contract test.

### A2. Stop, Copy, Regenerate, Edit & resend (browser)
- `assistant-answers.js`: Stop button while streaming (AbortController), message actions Copy / Regenerate, Edit on
  the last user message. Regenerate sends `noCache`.
- Browser tests for each, including Stop leaving the partial draft marked "Stopped" and no console errors.

### A3. Safe Markdown and citation previews (browser)
- New `markdown-lite.js` (block and inline parser to DOM nodes), used by `AnswerEvidence.fillAnswer`; citation
  preview popover (`role="tooltip"`, focus and hover, Escape closes).
- Tests: every construct, markup in model output stays text, `javascript:` and `http:` links become text, citations
  inside lists and tables, mutation check on the sanitising rules.

### A4. Saved chats (browser)
- `recent-questions.js` → `chat-store.js` (per workspace, limits as in the spec), side navigation "Chats" (New chat,
  search, rename, delete), Ask restores a chat and sends its last turns as history.
- Tests: limits, isolation per workspace, restore renders identically, quota errors handled, phone layout.

## Phase C: answer quality

### C1. Neighbouring passages
- `ChunkSearch.neighbours(workspaceId, documentId, chunk, radius)` (JDBC, one query for all hits);
  `HybridRetriever` joins neighbours into the hit's context after reranking; context cap.
- Tests: IT for the query; joined order; no duplicates when hits are adjacent; cap respected; setting 0 = today.

### C2. Variety across documents and broad questions
- Per-document cap applied to reranked candidates; broad-question detector (English, German, French words) doubles
  the limit within `RetrievalConfig.MAX_MAX_RESULTS`.
- Tests: caps, fewer-documents case, detector words, metrics.

### C3. Grounding retry
- `GroundedGenerator`: on `REJECTED`, one more answer with the stricter instruction and a second check; diagnostics
  record both drafts; metric `rag.grounding.retries{outcome}`.
- Tests: retry accepted, retry rejected, disabled setting, cache stores only accepted answers.

### C4. Evaluation
- Golden `multilingual-grounding-v1.json` (DE, FR); suites report per step; record results in
  `docs/corrective-rag-calibration.md` style note; defaults set from the owner's paid run.

## Phase B: scoping and modes

### B1. @mentions
- `QueryRequest.sources` (≤ 10 keys) → `DocumentFilter` with a set of sources (store queries use `= ANY`).
- Ask: `@` menu from `/api/documents` (listbox pattern, keyboard), chips, sent as `sources`.
- Tests: filter IT, API limits, menu keyboard and screen-reader roles, chips removal.

### B2. Presets
- `QueryRequest.preset` (`fast|balanced|deep`) mapped server-side to bounded values; Ask segmented control.
- Tests: mapping, invalid preset 400, UI state per chat.

### B3. Answer formats
- `AssistantPrompt` modes `memo`, `bullets`, `table`, `steps` with instructions; Ask mode picker lists them.
- Tests: prompt instructions, mode validation, picker.

## Verification per phase
Mutation checks (sanitiser, rewrite fallback, limits, caps, retry), full verify, frontend and load lanes, docs
(rag-service README, optimization report), squash-merge, push, CI. No deploy without the owner's go-ahead.
