# Next Client Redesign, Phase 3: Library Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn the Next client's Files page into the Library from the approved design: one table with stage chips and a "Next" column, live progress inside the row, one "Add documents" area for upload and paper import, the budget moved to Admin, open to every signed-in user for their own workspaces, and the preparation wizard removed from Ask.

**Architecture:** Next-owned files only (`frontend-next-service`); the classic client is untouched. Page access changes through a Next-specific Nginx config (the shared one keeps the classic client as it is). No API change: a signed-in user may already list, upload, screen, approve, reject, cancel and delete in their workspace (`ApiAccessPolicy`); budget, paper import and re-embedding stay administrator-only and their controls are hidden for others.

**Tech Stack:** Nginx config, vanilla JS/CSS, Playwright browser tests; the frontend-auth lane for the Nginx page check.

**Spec:** `docs/superpowers/specs/2026-12-18-next-client-redesign-design.md` (Library access: option a)

## Global Constraints

- Nothing a user can do today may be lost: upload (single, batch, folder), screen, review findings, approve, reject, cancel, retry, delete, bulk actions, CSV export, search, sort, filters, paper import (administrators), budget requests (administrators, now on Admin).
- The server keeps enforcing every right; hiding a control is never the only protection.
- No inline styles; 44 px targets on phones; no horizontal overflow at 375/768/1280 px; honest progress via `progress-model.js`.
- Commit trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- A non-administrator opening `/files` gets the page (not access-denied) but sees no budget, no paper import and no Admin link; an anonymous visitor is still sent to sign in; `/ops` stays administrator-only.
- A file with a running job shows its progress in its row and its Next action disappears while it runs.
- Chip counts match the rows each chip shows, including after a refresh changes a file's stage.
- Removing the wizard leaves no dead "Prepare a document" control on Ask; it points to the Library.
- The 2,000-file library still renders a window of rows (the existing windowing) and the table is not rebuilt on every progress poll.

---

### Task 1: Open the Library to signed-in users

**Files:** Create `frontend-next-service/nginx/default.conf` (copy of `frontend-service/nginx/default.conf` with `files.html` moved from the `_full_page_auth` location to the signed-in `_page_auth` location; `ops.html` unchanged); modify `frontend-next-service/Dockerfile` to copy it; `frontend-next-service/public/files.js` (non-administrators: hide budget and paper import, show the page). Test: the frontend-auth lane (`scripts/testing/test-frontend-auth.sh`, extend its checks for the Next image) and a browser test `FrontendLibraryAccessTest` (stub `/api/me` without `ROLE_FULL_ACCESS`).

- [ ] **Step 1: Failing tests:** browser: non-administrator sees the Library table and upload area, no budget panel, no paper-import form, no Admin link; administrator sees all of them. Nginx lane: signed-in non-administrator gets 200 for `/files` on the Next image and 403 for `/ops`; anonymous gets the sign-in redirect for both; the classic image still answers 403 for `/files`.
- [ ] **Step 2: Run; expect FAIL. Step 3: Implement. Step 4: Run; expect PASS. Step 5: Commit** (`Open the Next client's Library to signed-in users`).

### Task 2: Library table with stage chips, Next column and in-row progress

**Files:** Modify `frontend-next-service/public/files.html`, `files-library.js`, `files.js`, `files.css`, `files-progress.js` (renders into the row instead of a separate panel; the panel is removed). Test: `FrontendLibraryTableTest`; update `FrontendFilesSmokeTest`, `FrontendLiveProgressTest` (Next client only) where they assert the replaced tabs or panel.

**Interfaces:** Chips `button.library-chip[data-filter]` for `all`, `needs-you` (awaiting approval, uploaded and not screened, failed), `running` (queued or processing), `searchable`, `failed`, each with a count; the table gains a `td.next-action` with at most one button: Screen (uploaded), Review (awaiting approval), Retry (failed), none otherwise; a running row's stage cell holds the `progress-model.js` step label and a `<progress>`.

- [ ] **Step 1: Failing tests:** chip counts equal the rows shown for each chip; the Next column shows the single right action per status; a running row shows its step name and progress and no Next action; the separate Live processing panel is gone; a 2,000-file library still shows the first window of rows; a progress poll does not rebuild the table (marker survives).
- [ ] **Step 2–5:** run (FAIL), implement, run (PASS), commit (`Show the Library as one table with stage chips, a Next column and in-row progress`).

### Task 3: One "Add documents" area; budget moves to Admin; page named Library

**Files:** `frontend-next-service/public/files.html` (title and heading "Library", the upload panel renamed "Add documents" with the paper import inside it, budget section removed), `ops.html` (budget section added with the same ids, `files-budget.js` loaded), `ops.js` if it needs to start the budget. Test: update `FrontendFilesSmokeTest` budget assertions to `/ops`; extend `FrontendLibraryAccessTest`.

- [ ] **Steps 1–5:** failing tests (budget on Admin with the request form working; Library heading; paper import inside Add documents), run, implement, run, commit (`Move the budget to Admin and gather adding documents in one place`).

### Task 4: Remove the preparation wizard from Ask

**Files:** `frontend-next-service/public/index.html`, `assistant.js` (wizard markup, state and approval job list removed; "Prepare a document" becomes a link to `/files`), `assistant.css`. Tests: move the Ask-page upload journey in `FrontendUserJourneyTest` (Next client) to the Library; remove assertions about the wizard; add one that Ask has no upload controls and links to the Library.

- [ ] **Steps 1–5:** failing tests, run, implement, run, commit (`Move adding documents from Ask to the Library`).

### Task 5: Verification

- [ ] Mutation checks (chip filter wrong, Next action wrong for a status, progress not in row, budget visible to non-administrators, Nginx rule reverted), screenshots at 375/1280, full verify, frontend, load and frontend-auth lanes, docs (spec phase list, optimization report, README access note), commit, squash-merge into local `main`.

## Notes from the build

- The filter chips are `data-library-view` buttons: all, needs-you, active, indexed, failed (not the names planned above).
- The failed-file button is labelled "Try again" because the journey tests already use that wording.
- Ask lost the wizard entirely, not only its upload controls; `assistant-files.js` keeps `updateEmptyState` and `loadStorage`.
- The mutation run found three survivors (progress rendered at row build, row reuse while progress moves, stale Ask
  pointer); each now has a test and all 11 mutants are killed.
