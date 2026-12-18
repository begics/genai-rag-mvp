# Next Client Redesign, Phase 2: Ask Source Panel and How It Works Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Clicking a citation (or a source card's "Show in context") opens the passage in a source panel beside the answer on wide screens and as a bottom sheet on phones, with the quote highlighted, previous/next between the answer's sources and "Wrong source"; and the Next client gets its own How it works page inside the side navigation.

**Architecture:** One panel element per page, built by `answer-evidence.js` on first use and placed by CSS (fixed to the right at ≥ 1024 px, a bottom sheet below). Each answer registers its sources and callbacks under its evidence key, so a citation can open the panel without knowing the page. How it works becomes a Next-owned copy of the shared page with the side-navigation header; its scripts and styles stay shared.

**Tech Stack:** vanilla JS/CSS; Playwright browser tests.

**Spec:** `docs/superpowers/specs/2026-12-18-next-client-redesign-design.md`

## Global Constraints

- Change from the spec's phase list: the preparation wizard leaves Ask in **phase 3**, together with opening the Library to signed-in users; removing it now would take away the only way non-administrators add documents.
- The panel is a non-modal complementary region (`<aside aria-labelledby>`), not a dialog: the answer stays usable. Opening moves focus to the panel heading; Escape or Close returns focus to what opened it.
- Context text is set as text, the quote as a `<mark>` text node; nothing from the server is parsed as HTML.
- No inline styles; 44 px targets on phones; no horizontal overflow at 375/768/1280 px.
- `answer-evidence.js` is shared, so the classic client gets the panel too (it is being retired; no extra work for it beyond keeping its tests green).
- Commit trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- Two answers on the page: a citation opens its own answer's sources, never the other answer's.
- A slow or failed context request leaves the panel usable with a plain error and a retry, and a late response for a source the person has already left is not shown.
- Previous/next stop at the ends (no wrap that confuses the count), and the count says "2 of 3".
- On a phone the sheet does not cover the question box permanently: Close is reachable and Escape works.
- "Wrong source" in the panel and on the card report the same thing once (the card's button reflects a report made in the panel).

---

### Task 1: Source panel

**Files:** Modify `frontend-service/public/answer-evidence.js`, `frontend-next-service/public/assistant.css`, `frontend-service/public/assistant.css`. Test: `tests/rag-evaluation/src/test/java/com/begics/ragevaluation/FrontendSourcePanelTest.java`.

**Interfaces:** `AnswerEvidence.sourceSection(sources, key, { loadContext, reportWrong })` (unchanged signature) also registers `{ sources, loadContext, reportWrong }` under `key`; new `AnswerEvidence.openSource(key, number, opener)`; the card button becomes "Show in context" (class `source-open`) and calls `openSource`. Panel DOM: `<aside class="source-panel" id="source-panel" aria-labelledby="source-panel-title">` with `h2#source-panel-title`, `.source-panel-position` ("Source 2 of 3"), `pre.source-context` with `mark.source-match`, buttons `.source-panel-previous`, `.source-panel-next`, `.source-wrong`, `.source-panel-close`.

- [ ] **Step 1: Failing tests** (Next client; one check on the classic client): clicking citation 2 opens the panel with title "2 backup.md — passage 1", "Source 2 of 2", the context text with the excerpt in a `mark`, focus on the heading; Previous shows source 1, Next is disabled at the last source and Previous at the first; Escape closes it and focus returns to the citation; the card's "Show in context" opens the same panel; at 1280 px the panel is beside the chat (its left edge is right of the answer's right edge) and at 375 px it is a sheet (its top is in the lower 40 % of the viewport, full width) with a 44 px Close; with two answers, a citation in the first answer shows the first answer's source; a context request answering 500 shows "The passage could not be loaded." with a Retry button; a stalled request for source 1 that answers after moving to source 2 does not replace source 2's text; "Wrong source" in the panel sends the same feedback as the card and the card's button then reads "Reported as wrong"; hostile context text with `<img onerror>` stays text.
- [ ] **Step 2: Run; expect FAIL. Step 3: Implement.** Keep a monotonically increasing request token per panel so a late response is dropped. **Step 4: Run; expect PASS; run `FrontendAnswerEvidenceTest` and `FrontendAssistantSmokeTest` and update only the assertions about the removed inline context. Step 5: Commit** (`Open cited passages in a source panel beside the answer`).

### Task 2: How it works inside the Next client

**Files:** Create `frontend-next-service/public/how-it-works.html` from the shared page with the side-navigation header of `index.html` (same rail markup, `app-shell.css`, `recent-questions.js`, `app-shell.js`); remove `how-it-works.html` from `frontend-next-service/shared-assets.txt`; keep `how-it-works.js`, `how-it-works.css`, `how-map.*` shared. Test: extend `FrontendGuiAuditFixesTest.g17EveryPageUsesTheSameNavigationLabelsInBothClients` to include the Next `/how-it-works` with labels Ask, Library, Admin, and `FrontendNavigationShellTest` (rail present on `/how-it-works`, "How it works" has `aria-current="page"`).

- [ ] **Step 1: Failing tests. Step 2: Run; expect FAIL. Step 3: Implement**; run `check-frontend-assets.py`. **Step 4: Run `FrontendGuideSmokeTest`, `FrontendGuiAuditFixesTest`, `FrontendNavigationShellTest`; expect PASS. Step 5: Commit** (`Give the Next client its own How it works page in the side navigation`).

### Task 3: Verification and docs

- [ ] **Step 1: Mutation checks:** late response not dropped; panel opens the other answer's source; Escape ignored; previous/next wrap; focus not returned; context as HTML. Each must fail a test.
- [ ] **Step 2: Screenshots** at 375 and 1280 px with the panel open; visual check.
- [ ] **Step 3: Full verify, frontend and load lanes, `git diff --check`. Step 4: Spec phase list (wizard moved to phase 3), optimization report; commit; squash-merge into local `main`.**
