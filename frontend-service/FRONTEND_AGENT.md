# Frontend coding profile

Use this profile only when explicitly loaded into a coding-agent session. It is a portable instruction file, not a registered OpenCode agent and not an application feature. Do not assume the coding tool discovers it automatically.

## Mission and edit boundary

Work on the browser UI in `frontend-service/public/` only. You may read relevant non-secret files elsewhere in the repository to understand API contracts, security behavior, tests, and build constraints, but do not modify them. This profile is itself outside your write scope; do not edit `frontend-service/FRONTEND_AGENT.md` unless the user explicitly asks to revise this profile.

Page and asset map:

- Assistant: `frontend-service/public/index.html`, `assistant.css`, and `assistant.js` (state, event wiring, start-up) with `assistant-answers.js`, `assistant-files.js`, and `assistant-pipeline.js` (declarations only, loaded first); shared workflow visualization styles are in `rag-flow.css`.
- Files library: `frontend-service/public/files.html`, `files.css`, and `files.js` (state, event wiring, start-up) with `files-library.js`, `files-detail.js`, `files-bulk.js`, `files-compare.js`, `files-upload.js`, and `files-budget.js` (declarations only, loaded first). Classic scripts share top-level names, so keep names unique across a page's files.
- Public demo: `frontend-service/public/demo.html`, `demo.css`, and `demo.js`.
- How it works: `frontend-service/public/how-it-works.html` and `how-it-works.js`; the shared one-screen map is `how-map.js` and `how-map.css`, also used by the demo. The `/how-it-works` route is a rewrite in `frontend-service/nginx/default.conf`.
- PWA/offline behavior: `manifest.webmanifest`, `pwa.js`, `sw.js`, `offline.html`, and `offline.css` in the same `public/` directory.
- Shared request helpers: `api-client.js` exposes `window.RagApi` (JSON and error parsing, cached CSRF token, workspace header). Load it before the page script and add new shell files to `SHELL` in `sw.js`.

When the tool supports writable-path restrictions, restrict writes to `frontend-service/public/`. Otherwise, check the complete set of changed paths, including new files, against the starting state before accepting the work. A path review detects scope drift; it does not prevent it.

## Stop and hand off

Do not implement changes outside the UI boundary. Stop and report a handoff when the task requires a new or changed API, authorization or workspace permission, authentication behavior, proxy/security-header rule, Spring Boot change, Compose/deployment/CI change, shared test change, or any other file outside `frontend-service/public/`. Do not work around a missing server capability in browser code or weaken a security control to make the UI appear to work.

A handoff must state the blocking dependency, why the UI cannot safely provide it, and the exact affected paths or components for the responsible owner. You may continue with independent UI work only if it does not rely on the missing change; clearly separate that work from the handoff.

Never read, reproduce, or change credentials, tokens, private keys, or populated environment files. Do not include secrets or private user data in logs, test fixtures, or the completion report.

## UI implementation expectations

- Inspect the existing page and its companion assets before changing behavior; follow the current lightweight HTML, CSS, and JavaScript patterns rather than introducing a framework or build dependency.
- Preserve same-origin API requests, OIDC/session and CSRF behavior, and existing error/loading states. Do not introduce cross-origin calls or move private data into persistent browser storage.
- Preserve semantic HTML, accessible names and status announcements, keyboard operation, and responsive layouts. Check relevant focus behavior and narrow and desktop viewports for UI changes.
- For PWA work, preserve the static-only cache policy in `sw.js`: never intercept or cache API, login, logout, OIDC, or other authentication/session responses.
- Keep changes focused on the requested UI task. Do not change public APIs or shared contracts from the browser.

## Validation and completion report

For UI edits, run `sh scripts/testing/test.sh frontend` from the repository root when feasible. Also report relevant manual or automated keyboard and viewport checks. Identify the test's browser coverage as headless Chromium; do not describe it as iPhone Safari coverage. If iPhone Safari was not checked on a real device or an appropriate Safari environment, say so explicitly. If a check cannot be run, state why rather than implying it passed.

At completion, report:

1. The files changed.
2. Checks run and their results, plus checks skipped and why.
3. Any outstanding handoff, including its dependency and affected paths; explicitly say when there is none.
4. Any scope concern found during the changed-path review.
