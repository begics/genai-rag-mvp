# Conversation, answer quality and scoping (from agent-rag-mvp)

**Status:** decided 2026-12-20: phases A (conversation), then C (answer quality), then B (scoping); saved chats in the
browser only; private sources (Notion, Confluence, Drive) and SearXNG skipped. Plan:
`docs/superpowers/plans/2026-12-20-conversation-quality-scoping.md`. Source of the ideas: `agent-rag-mvp` v0.31.

## Why

Ask treats every question on its own, shows plain text and has no way to stop, copy, redo or edit; retrieval returns
the top five passages even when they come from one document or cut a sentence in half; and scoping a question to a
document needs the filter field. These are the largest day-to-day gaps against `agent-rag-mvp`.

## Non-goals

Answering from catalog or web text; server-side chat storage; private connectors; SearXNG; entity graph and
similarity answer cache (only if evaluation later shows a need).

## Phase A: conversation on Ask

- **Follow-up questions.** The browser sends up to the last 3 turns of the current chat (question and the first 600
  characters of each answer) as `history` with the question. When history is present, the planner model rewrites the
  question into a standalone search question (structured output, same strictness as the planner); the rewrite is used
  for search, answer and grounding (an answer to "and its price?" needs the resolved question too). `executionMetadata.standaloneQuestion` carries it;
  Ask shows "Searched for: …" when it differs. Failure of the rewrite falls back to the question as asked. Nothing is
  stored on the server. History counts toward request size limits (max 3 turns, 2,000 characters per turn).
- **Stop** (aborts the stream; the partial draft stays marked "Stopped"), **Copy** (answer text with numbered sources
  as plain text), **Regenerate** (same question and history, `noCache=true` so the answer cache is skipped for this
  request only), **Edit & resend** (on the last question: puts it back in the box; the turns after it are dropped).
- **Safe Markdown** for answers: headings, lists, bold/italic, inline code, code blocks with Copy, tables and links
  (https only, `rel="noopener noreferrer"`), built from DOM nodes; never `innerHTML`. Citations keep working inside
  Markdown. Hovering or focusing a citation shows a small preview of the passage.
- **Saved chats** in the browser per workspace (localStorage, at most 30 chats, 50 turns each, oldest dropped):
  side-navigation list under Recent questions becomes "Chats" with New chat, search, rename and delete. Stored
  answers keep sources and metadata so a reopened chat renders the same way. Clearing site data removes them; the
  page says so.

## Phase C: answer quality (each step behind a setting, kept on only if the paid evaluation does not get worse)

- **Neighbouring passages** (`rag.retrieval.neighbours`, default 1): after reranking, the passage before and after
  each hit in the same document is joined to it (one context block per hit, deduplicated, total context capped);
  citations still point at the hit.
- **Variety across documents** (`rag.retrieval.max-per-document`, default 3): before the final cut, at most N
  passages per document unless fewer documents exist.
- **Broad questions** ("summarize", "compare", "overview", "contrast", "zusammenfassen", "vergleiche", …): the result
  limit is doubled (bounded by the workspace maximum) and variety is enforced.
- **One retry after a failed grounding check** (`rag.generation.grounding-retry`, default on): a second answer with a
  stricter "only state what the passages say" instruction and a second check; abstain only if it also fails.
- Evaluation: the `corrective-live` and `rag-live` suites plus a new multilingual golden set (German, French) report
  the effect of each step.

## Phase B: scoping and modes

- **@mentions** in the question box: typing `@` lists workspace documents (keyboard and screen-reader operable);
  chosen documents appear as removable chips and are sent as `sources` (up to 10 keys), which the search uses as a
  filter (extends today's single `source`).
- **Presets** Fast / Balanced / Deep per question: Fast = 3 passages, no Agent, no corrective second search;
  Balanced = today's defaults; Deep = Agent mode, 8 passages, neighbours 2. Sent as `preset`; the server maps it to
  bounded values.
- **Answer formats** as assistant modes: memo, bullet points, comparison table (next to support, procedure, summary;
  the existing procedure mode already gives step-by-step answers).

## Rules for all phases

Same API access as today (Ask is for every signed-in user); all new text from models is untrusted and rendered as
text; CSP unchanged (no inline styles or scripts); 44 px touch targets on phones; each phase: browser and unit tests,
mutation check, full verify, frontend and load lanes, merge, CI; deployment on the owner's go-ahead.
