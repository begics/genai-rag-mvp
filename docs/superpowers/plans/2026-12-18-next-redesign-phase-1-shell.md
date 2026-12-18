# Next Client Redesign, Phase 1: Shell Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give every Next client page the side navigation from the approved design: Ask, Library and Admin (administrators), recent questions with "New question" and "Clear history", How it works and the account at the foot, and a menu button on phones.

**Architecture:** Keep each page's existing `header.topbar` markup and ids (scripts and tests rely on them); `app-shell.css` lays it out as a left rail at 1024 px and wider and as a top bar with a menu toggle below that; `app-shell.js` renames the links, adds the toggle and renders the recent-questions section from a new browser-only store, `recent-questions.js`. The Ask page records each question it sends and fills the box when a recent question is chosen, through the existing `rag-pending-question` hand-off (it fills, never sends).

**Tech Stack:** static HTML/CSS/vanilla JS in `frontend-next-service/public`; Playwright browser tests (`-Pfrontend`).

**Spec:** `docs/superpowers/specs/2026-12-18-next-client-redesign-design.md`

## Global Constraints

- Next client only; the classic client is not changed (it is being retired).
- CSP `style-src 'self'`: no inline styles; set nothing through `style=`.
- Touch targets ≥ 44 px on phones (`SMALL_TARGETS` must report `[]` at 375 px); no horizontal page overflow at 375/768/1280 px.
- Recent questions stay in the browser: `localStorage` key `rag-recent-questions:<workspaceId>`, newest first, duplicates (exact text after trimming) moved to the top, at most 50, each at most 300 characters; nothing is sent to the server.
- Routes and existing element ids stay; labels become Ask (`/assistant`), Library (`/files`), Admin (`/ops`), How it works (`/how-it-works`, in the rail foot). Library and Admin keep `data-full-access` until phase 3 changes access.
- The workspace switcher stays where each page has it today (its state is page-specific); moving it into the rail foot belongs to phase 3 with the Library rework.
- Commit trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- A recent question is only filled into the box, never sent (a send would cost money and surprise the user).
- Switching workspace shows that workspace's history only; questions never leak between workspaces.
- Text from storage is rendered as text (a stored `<img onerror>` must not run).
- With storage unavailable or corrupt (private mode, invalid JSON), pages still work and show no history.
- The phone menu is reachable by keyboard, announces its state (`aria-expanded`) and closes on Escape.

---

### Task 1: Recent-questions store

**Files:** Create `frontend-next-service/public/recent-questions.js`; add it to `frontend-next-service/public/sw.js` SHELL and to `index.html`, `files.html`, `ops.html` before `app-shell.js`. Test: `tests/rag-evaluation/src/test/java/com/begics/ragevaluation/FrontendRecentQuestionsTest.java`.

**Interfaces:** Produces global `RecentQuestions` with `list(workspaceId) → string[]`, `remember(workspaceId, question) → void`, `clear(workspaceId) → void`; a missing workspace id uses the key suffix `default`.

- [ ] **Step 1: Failing browser test** on `nextBaseUrl + "/assistant"` via `page.evaluate`: remember three questions → `list` newest first; remembering an existing one moves it to the top without a duplicate; 60 remembered → 50 kept; a 400-character question is stored as its first 300 characters; blank questions are ignored; workspace A's list is not in workspace B's; `clear(A)` empties A only; `localStorage.setItem(key, "{not json")` → `list` returns `[]` and `remember` still works.
- [ ] **Step 2: Run** `./mvnw -B -q -pl tests/rag-evaluation -Pfrontend test -Dtest=FrontendRecentQuestionsTest -Dsurefire.failIfNoSpecifiedTests=false`; expect FAIL.
- [ ] **Step 3: Implement** as an IIFE exposing a frozen `window.RecentQuestions`; every storage call in `try/catch` (storage may be unavailable). Run `python3 scripts/testing/check-frontend-assets.py` (expect OK).
- [ ] **Step 4: Run; expect PASS. Step 5: Commit** (`Keep recent questions in the browser, per workspace`).

### Task 2: Side navigation shell

**Files:** Modify `frontend-next-service/public/app-shell.js`, `app-shell.css`; `index.html`, `files.html`, `ops.html` (the How it works link moves after the account controls). Test: `tests/rag-evaluation/src/test/java/com/begics/ragevaluation/FrontendNavigationShellTest.java`.

**Interfaces:** Consumes `RecentQuestions`. Produces in the rail: `<section class="rail-recent" aria-labelledby="rail-recent-heading">` with heading "Recent questions", `<ol>` of `<button class="rail-question">` (text only), a "New question" link to `/assistant` and a "Clear history" button; `<button class="rail-menu" aria-expanded aria-controls="app-rail-body">Menu</button>` shown below 1024 px.

- [ ] **Step 1: Failing browser tests** (Next client): at 1280 px the header is a left column (its bounding box is taller than wide and starts at x = 0) and `main` sits to its right; visible link texts are `["Ask", "Library", "Admin"]` for an administrator plus "How it works" in the foot; for a signed-in non-administrator Library and Admin are hidden (stub `/api/me` without `ROLE_FULL_ACCESS`); with stored questions the rail lists them as buttons, newest first; "Clear history" empties the list and storage; at 375 px the rail body is hidden until "Menu" is pressed, `aria-expanded` flips, Escape closes it and returns focus to the button; `SMALL_TARGETS` is `[]` at 375 px; no horizontal overflow at 375/768/1280 px on `/assistant`, `/files`, `/ops`; a stored `<img src=x onerror=window.pwned=1>` question renders as text and sets nothing.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.** CSS grid on `body` at ≥ 1024 px (`header.topbar` in column 1, the rest in column 2, rail sticky full height); below that a top bar whose body collapses behind the menu button. `app-shell.js` sets the labels, builds the recent section for the active workspace (`sessionStorage["rag-workspace-id"]`), re-renders on a `rag-recent-questions` window event and on `storage` events, and wires the menu.
- [ ] **Step 4: Run the new tests; expect PASS. Step 5: Commit** (`Lay the Next client out with a side navigation and recent questions`).

### Task 3: Ask page records and reuses questions

**Files:** Modify `frontend-next-service/public/assistant.js`, `app-shell.js`. Test: extend `FrontendNavigationShellTest`.

**Interfaces:** Consumes `RecentQuestions.remember`; dispatches `window.dispatchEvent(new Event("rag-recent-questions"))` after remembering; a rail question click calls `sessionStorage.setItem("rag-pending-question", text)` and, on `/assistant`, fills `#question` directly and focuses it; elsewhere it navigates to `/assistant`.

- [ ] **Step 1: Failing tests:** asking a question on `/assistant` adds it to the rail at the top; clicking it on `/assistant` fills `#question`, focuses it, and sends no request (`apiCalls` unchanged); clicking it on `/files` lands on `/assistant` with the box filled and nothing sent; "New question" on `/assistant` empties and focuses the box.
- [ ] **Step 2: Run; expect FAIL. Step 3: Implement** (remember in the `ask-form` submit handler before the request, using the active workspace id). **Step 4: Run; expect PASS. Step 5: Commit** (`Remember asked questions and refill them from the rail`).

### Task 4: Existing tests, verification and docs

**Files:** Modify tests that assert the old Next labels (`FrontendGuiAuditFixesTest` line ~217 and any `FrontendShellSmokeTest` label checks) to the new labels for the Next client only; `docs/optimization-report.md` (short section); the spec's phase list (mark phase 1 done).

- [ ] **Step 1: Run** `sh scripts/testing/test.sh frontend`; update only assertions that encode the old Next labels or the old top-bar position, each with the reason in the commit message.
- [ ] **Step 2: Mutation checks** (restore after each): storage key without workspace id; cap removed; duplicates kept; `innerHTML` for a question; rail click sends the form; menu without `aria-expanded`; Escape not handled. Every mutant must fail a test.
- [ ] **Step 3: Screenshots** of `/assistant`, `/files`, `/ops` at 375 and 1280 px (temporary test, deleted after), visual check.
- [ ] **Step 4: Full checks:** `./mvnw -B verify`, frontend lane, load lane, `git diff --check`. **Step 5: Docs, commit, squash-merge `feat/next-redesign` phase 1 into local `main`.** Pushing and deploying need the owner's go-ahead.
