# Optimization plan: validation report

Closes workstream 8 of [optimization-plan.md](optimization-plan.md). Validated on main `9fbc362`
(after PR #72). Everything below is either a check that ran or a hypothesis that did not; the two are
kept apart.

## Delivered

| Workstream | PR | Change |
|------------|----|--------|
| 2 Duplicate uploads | #66 | Both assistants reuse one `Idempotency-Key` per workspace and unchanged batch; it rotates on success, changed selection or a definite 4xx. Classic keeps the selection after a failure. |
| 3 Ops selection | #67 | Dataset selector rebuilt only when the catalog changes; explicit reselection when the choice disappears; stale workspace/request responses dropped; one timer per feed; hidden-tab pause. |
| 4 Storage listings | #68 | One listing per owned prefix per usage read (W+1 to W); one aggregate quota check per upload batch (B x W to W). |
| 5 Large libraries | #69 | Indexed job/document lookups, single-pass counts, unchanged polls no longer rebuild the table. |
| 6 Limits and accessibility | #70, #71 | Upload limit separated from the fixed 50 MiB indexing limit; asset-consistency script and structural accessibility smoke test. |
| 7 RAG cost | #72 | Profile and decision rules (document only). |
| 1 Baseline | not done | See "Deferred". |

## Validation that ran (local, offline, stubbed providers)

- `./mvnw -B verify` on main: BUILD SUCCESS, coverage gate met, 629 tests in the evaluation module and
  all module suites green.
- Deterministic load regression (`-Pload`): passed.
- Frontend smoke (`scripts/testing/test.sh frontend`): 90 tests passed, including the asset check and the
  accessibility audit.
- Images: the classic and next frontend images built from their Dockerfiles. The backend images are
  built by the CI `build images` job, which passed on every merged PR.
- Compose: `compose.yaml` plus each overlay (integration_test, dev_test_2, langfuse, langsmith)
  validates with `docker compose config`. The overlays need secrets that are not in the repository, so
  they were validated with placeholder values; their real values were not read or tested.
- CI on each merged PR: all five jobs (build images, frontend smoke, load regression, maven, verify).
  One `build images` failure on #68 had no cause in the log, the maven job on the same code passed,
  and a re-run of only the failed jobs passed. One mockup smoke test flaked once locally on #70 and
  passed on rerun; both are unexplained transient failures, not fixed.

## Observed versus hypothesized

Observed (by test or by construction):
- A retry after an unconfirmed upload now sends the same key (browser test, Next client).
- An unchanged Files poll keeps the rendered rows (browser test, classic client).
- The Ops selection survives a catalog refresh and requires reselection when the dataset is gone.
- Storage reads and upload batches make the listed number of prefix listings (mock-verified counts).

Hypothesized, not measured: every latency, payload-size, request-count and render-time benefit. The
listing counts are exact; their effect on RustFS latency is unmeasured. The Files render change is
structural. The RAG cost split is unmeasured by design (see [rag-cost-profile.md](rag-cost-profile.md)).

## Configuration differences found

- Upload limit (`rag.limits.file-bytes`, at most 50 MiB) and indexing limit (extractor constant,
  50 MiB) are separate; the clients now treat them separately. No API field exposes the indexing limit.
- Next's guided flow handles one document per run; the classic client and Files keep batch uploads.
- The Next image owns its assets and inherits only those in `shared-assets.txt`; the asset check
  verifies both service-worker lists against that.

## Deferred (needs evidence or a decision)

- Scripted user journeys: `FrontendUserJourneyTest` runs, in both clients, against a small stateful stub
  that plays the backend and the worker: upload, screen, review and approve, ask a cited question, delete;
  rejection at review (never indexed); and a failed indexing run (failure message visible, file not
  searchable, "Try again" recovers); and a three-file batch uploaded in one request, screened with one
  action, approved together in the review dialog and deleted with one action. Workspace switching is
  covered in three tests: each workspace shows only its own files and selection does not follow the user,
  an upload lands in the active workspace, a late answer for a workspace just left never replaces the
  current library, and the chosen workspace carries to the Assistant and its questions
  (`X-Workspace-ID`). Fixed: a refresh belongs to the workspace it started in, so switching workspace while a slow
  refresh for the previous one is pending loads the new library at once and drops the late answer. The Next client's preparation wizard has two journeys: upload, screening, review, a reload in the middle of
  the review (the wizard returns to the same step and nothing is uploaded or screened again), approval, a question limited
  to the new file; and a failure inside the wizard that recovers through its retry. A batch with mixed outcomes is covered in both clients: one file is approved, one is refused at approval (the notice reads "1 approved for indexing; 1 failed") and then rejected, and one fails at screening and is retried and approved; each outcome stays on its own file. Not covered: a real backend, worker or provider.
- Workstream 1 baseline: both built frontends against stubbed providers with request, byte, render and
  p50/p95 measurements. Not run.
- Job-only polling: done (timer polls read the job list only, full refresh on a job status change and every 10th poll). Row-level DOM diffing: done for the Files table in both clients (unchanged rows are kept and reconciled in place). The Files table renders a window of 100 matching files with a "Show more" control (client-side, no API change; select all and bulk actions still cover every match). The Assistant page's stored-files list has the same window (50 files). Server-side pagination of the API payload was decided against: the S3 listing is needed anyway for quota totals, search, filters and status counts would have to move to the server, and the job list is already capped by the server (all awaiting-approval jobs plus the 20 most recent).
- RAG instrumentation: done (#74, #75, #76 and the `plan` stage timer). The real-provider split is still unrun (paid); the runbook and reader script are in `docs/rag-cost-profile.md` and `scripts/testing/stage-split.py`.
- Accessibility beyond structure: upload boundaries, live-region stability, expired sessions and
  keyboard order are now enforced; contrast was measured and left unchanged (see
  `docs/accessibility-findings.md`). Dialog focus and the question/search focus indicators are now checked (the search box had no
  focus indicator and got one). Screen-reader behaviour and readable source links are still unchecked. No axe or screen reader was run.
- Rollout. The integration VM still runs `6906b58`. The dev_test_2 run predates the final lease fixes;
  the exact candidate must be verified with disposable recovery data before any integration deploy.
  No deployment was done for this plan.

## Additive API changes from the API audit

Safe, additive changes only; every existing status, field and message is unchanged except where noted.

- Approve and reject conflicts (409) add `currentStatus` and `reviewedBy`, so a client can say where the job is now.
- Validation failures keep `detail` and add `errors: [{field, message}]` (field names only, never the rejected value).
- Every problem body also carries `message` (same text as `detail`), so JSON and stream errors share one key.
- The 429 from the rate limiter adds `message`, `errorId`, `retryAfterSeconds` and an `X-Error-ID` header; the 503 for a full
  queue adds `Retry-After`.
- Prompt promote and register refusals now return 409 with the reason instead of 500 (the one status change; no client reads it).
- `limit` on knowledge-gaps and events is clamped to 1 to 100, so a negative value no longer reaches SQL.
- New tests: HTTP contract tests for the indexing, ragas, limits and budget controllers using the real error handler, and an
  integration test that concurrent approve and approve, and approve and reject, have exactly one winner.

Not done, by decision or because they need a client change: waiting out a 429 during bulk approve (F1), a retry idempotency key
(F3), ops pages showing server reasons (F7), limits fields for the clients (F11), the 401/403 bodies (F6, touches the security
chain), rate limits for paid endpoints (F9), and who may call statistics, cancel and budget (F8). Details are in the audit.

## The 8-hour plan: audits, parallel GUI and API lines, test reliability and review (2026-12-18)

What was done, in order, and what each result was.

1. **Audits (read-only, two agents in parallel).** `docs/gui-audit.md` lists 21 findings for both clients and
   `docs/api-audit.md` lists the endpoints and 19 findings. Each is marked SAFE or DECISION.
2. **GUI line (both clients, one commit per finding, tests per fix).** G01 visible storage-load error in the Next
   assistant, G02 focus moves with view and step changes, G03 `.sr-only` defined, G04 classic assistant visual order,
   G05 folder inputs out of the tab order, G06 shared sign-out styles, G08 "not loaded" instead of stale "Loading",
   G14 skip link, G15 label-in-name, G16 group roles, G17 Next labels match what it renders. G02 and G08 were also
   checked by reverting the fix and seeing the test fail.
3. **API line (additive only).** See the section above: conflict status on approve and reject, field errors, `message`
   on every problem body, the 429 and 503 recovery fields, 409 for prompt refusals, a limit clamp, HTTP contract tests,
   and a concurrent-approval integration test.
4. **Test reliability.**
   - Mutation check: 12 behaviours broken on purpose, table in `docs/frontend-baseline.md`. Two survived and exposed
     two weak tests; both were strengthened and now kill their mutation.
   - Flakiness: the frontend lane ran 10 times (133 tests each) and the load lane 3 times, with no failure.
5. **Review.** A high-effort review of the changes since `c63eddc` found no correctness bug and six nits plus one
   pre-existing issue. Fixed: focus is only moved when the control that had it was removed or hidden (the user's own
   click-away is respected), the load error hides on sign-out and is not re-announced, extras cannot replace reserved
   problem fields, and the 429 reference is logged. Not changed: `reviewedBy` in the 409 (the job list already
   returns it to the same callers); custom validation messages (none use `${validatedValue}` today).

### Still open

- The approval-pending job list holds about 91 % of the Assistant page's DOM at 2,000 files (5,995 of 6,569 nodes in
  the Next client). Windowing it was dropped earlier by decision.
- API: nothing open. F6, F8, F9 and F12 are done, see below.
- The real-provider stage split (owner runs it, see `docs/rag-cost-profile.md`) and the integration VM redeploy.

### Bulk approve and bulk screening wait out the rate limit (F1)

The server allows ten approvals (and ten screenings) a minute per client, so a bulk action on more than ten files used
to fail every file after the tenth. Both clients now read the wait time from a 429 (`retryAfterSeconds` in the body,
else the `Retry-After` header), tell the user "the server limits how fast files are handled, waiting N s", and send the
same request once more (same idempotency key for screening). A wait over 60 seconds, or a limit that does not clear after
one wait, is reported for that file as before; the wait can be stopped with the existing Stop control. Covered by a
12-file journey (the eleventh approval refused once, all twelve finish) and a persistent-limit journey, in both clients.
The limit itself is unchanged.

### Try again never creates two jobs (F3), and ops pages show the server's reason (F7)

- Screening a file again sends an Idempotency-Key derived from the file's latest job (`screen-after:<job id>`), so a
  retry after a lost response is answered with the job the server already created. A repeat click while the request
  is on its way is ignored. A file that was never screened still gets a fresh key. Bulk screening uses the same key.
  Covered in both clients by a journey with a double click and a lost response; it fails with a random key or without
  the click guard.
- Both ops pages now read errors through the shared parser, so a refused request shows the server's reason and error
  reference (for example "Period must be between 1 and 90 days. Error reference: ...") instead of "Request failed (400)".

### The clients take the index-size limit and the retry ceiling from the server (F11)

`/api/limits` keeps every existing field and adds `indexFileBytes` (the largest file that can be indexed,
`S3DocumentReader.MAX_INDEX_DOCUMENT_BYTES`) and `maxAttempts` (processing attempts before a job is dead-lettered,
`IndexingJobStore.MAX_PROCESSING_ATTEMPTS`, now also used by the worker; the recovery SQL still writes the number and
says so). Both clients use them for "Too large to process (N MiB maximum)", the retry and attempt counters and the
Assistant's file notes, and fall back to 50 MiB and 4 until the limits load. Covered by a MockMvc test of the response
and a browser test in both clients that serves other values; it fails on the old client code.

### Business refusals in the improvement store are 409 and 404, not 500; F19 needs no change

- Deciding a retrieval recommendation that is no longer pending now returns 409 with that reason from the store as well
  (the service already did so under a row lock; the store's guard was the backstop and surfaced as an anonymous 500).
- Promoting a prompt version that does not exist returns 404 "Prompt version does not exist: <version>" instead of 500.
- Left as 500 on purpose: "Workspace has multiple active prompt versions" and "Decided retrieval recommendation
  disappeared" are broken invariants, not refusals.
- F19 (`@Valid` on the ops evaluation, ragas and budget request bodies): checked and not changed. The three records
  carry no constraints, and each service already rejects bad input with a specific 400 reason ("Unknown evaluation
  dataset", "Paid evaluation must be explicitly confirmed", "Enter a positive CHF amount with at most two decimals").
  Adding constraints would duplicate those checks and replace the specific reason with the generic validation message.

### Deleting and screening the same file can no longer interleave (F17)

Delete took the user's lock and refused when the file had an active job, but screening took no lock, so a screening
request could create its job between that check and the delete's commit, and the job then failed on a missing file.
Both now take a per-file advisory lock (`IndexingJobStore.lockObjectKey`), which also covers two members of one
workspace. Screening creates its job in a short transaction under that lock: it refuses with 409 "This file is being
deleted or is still uploading" when a pending deletion exists (the object itself is removed after the delete commits),
runs the existing size check, creates the job, commits, and only then dispatches it. A delete that comes second waits
and then sees the active job, as before. `DeleteScreenRaceIT` runs both orders on Postgres plus the plain and failed
cases; both race tests fail when the screening lock is removed.

### Creating a workspace or an incident note twice (F10)

Both creates now accept an optional `Idempotency-Key` header, so a retry after a lost answer returns the first
result instead of creating a second workspace or note. Without the header nothing changes. `create_requests`
(migration V45) stores, per user, scope and key, a request fingerprint and the id of the created item; the scope is
`WORKSPACE`, or `INCIDENT:<workspace id>`. A per-key advisory lock makes two simultaneous retries wait and return one
result. The same key with a different body is a 409, a key that is not 1 to 200 visible ASCII characters is a 400, and
keys older than 7 days are purged hourly. Signal-linked notes already had a unique index, so the new path matters for
notes without a signal and for workspaces.

Both clients send the key: the workspace "New" button keeps one key per name until the create succeeds (a different
name gets a new key), and the incident form uses one id per opened form plus a hash of the text, so an identical retry
reuses the key and an edited note gets a new one. `IdempotentCreationsIT` has 10 tests on Postgres (replay, conflict,
no key, other user, invalid key, concurrent retries, purge). One browser test per create covers both clients, and
four client mutations (no header, a new key on every attempt, no body hash, a random key) each fail one of them.

### Unchanged lists are answered with 304 (F12)

`GET /api/storage`, `/api/indexing-jobs` and `/api/documents` now carry an `ETag`, a hash of the response body, and
answer 304 with no body when the request's `If-None-Match` matches (`ListEtagFilter`, in the API security chain). The
responses stay `Cache-Control: no-store`, so the browser still keeps nothing on disk: `RagApi.request` holds the last
body of each list in memory, per workspace, sends its tag back, and turns a 304 into the 200 answer it stands for, so
no page code changed. A different workspace never sends another workspace's tag, and the tag can only match identical
content. This saves the transfer and the JSON parse of an unchanged list; the server still builds the list, so it does
not reduce database work. `ListEtagFilterTest` (7 tests), a test through the real security chain
(`DocumentSecurityTest`), a gateway test that the ETag and the 304 are relayed
(`SecurityConfigurationIntegrationTest`) and one browser test for both clients. Mutations (no tag sent, 304 not
converted, key without workspace) each fail it.

### Who may call statistics and cancel, and limits on paid and repeatable routes (F8, F9)

Decided by the owner: signed-in users without the full-access role may now call `GET /api/documents/{id}/statistics`
and `POST /api/indexing-jobs/{id}/cancel`, which the Files page already uses; both are scoped to the caller's
workspace by their controllers. Budget routes, reindex and the other administrative routes still need full access. The
list of routes open to signed-in users used to be written out in both the gateway and the backend; it now lives in
`ApiAccessPolicy` (shared module), which both read, so they cannot drift.

Per-client, per-minute limits were added on top of the global 300: 10 for the routes that start paid work (`POST
/api/ops/ragas/jobs`, `/api/ops/evaluations`, `/api/self-improvement/cycle`) and 30 for create workspace, feedback,
cancel (one bucket for all job ids) and `DELETE /api/uploads`. A refused request has the same 429 body and
`Retry-After` as the existing limits. Because bulk stop and bulk delete send one request per file, both now use the
same wait-and-retry-once helper as bulk approve, so a selection of more than 30 files finishes instead of failing
files. Tests: exact allowed counts per route (`RateLimitFilterTest`), a gateway test for the new open routes and the
routes that stay closed, a backend test for cancel by a limited user, and a browser test per bulk action for both
clients. Removing either new policy entry, or the retry in the bulk loops, fails a test.

The 429s are keyed by the client address, which was checked afterwards (see "Rate-limit client address behind the
proxy" below).

### Design decisions applied

The owner decided the open design calls (see `docs/accessibility-findings.md` for the detail): text colours were darkened
to reach AA in both clients with no change to backgrounds or layout; on phones every control is at least 44 px; the
budget request form and the Operations controls use the existing field, label and button looks; the navigation labels
are Ask, How it works, Files and Ops in both clients, with the account name and Sign out added to classic Files and Ops;
the classic assistant has one "Choose files" button and a top-aligned Q&A panel; the Next Ask view has one "Prepare a
document" control. New regression tests: AA contrast on the four pages in both clients, 44 px controls on a phone, the
labels and account controls, the single file control, and the panel height. The row checkbox in both Files tables is now
inside a label (`row-select`) so that its click area is 44 px on a phone.

### Charts, sorting and CSV export (frontend only)

Inspired by a dashboard sample the owner shared (an unlicensed single-page file with inline styles and scripts), but none
of its code is used: it would not pass the CSP (`script-src 'self'; style-src 'self'`) and it would have replaced the
existing designs. The new `charts.js` is shared by both clients, vanilla, with no new dependency; every node is built
with `textContent`, and widths are set through the CSSOM, which the CSP allows.

- **Files:** a "Files by status" stacked bar (searchable, needs review, in progress, failed/rejected/stopped, uploaded but
  not screened; each file counted once by its latest status), sortable File, Status and Size columns plus a sort select
  (the select is the only sort control on a phone), and an Export CSV button. The export covers every file that matches
  the current filters and sort, not only the 100 rows on screen. Every field is quoted and a field that starts with `=`,
  `+`, `-`, `@`, tab or CR gets a leading `'`, so a hostile filename cannot become a spreadsheet formula.
- **Ops:** bars for the AI-judged scores (relevance, groundedness, citation support, on the 4-point scale) and for open
  notes and file outcomes by incident stage.
- Each chart has a "Show data table" toggle (`aria-expanded`, `aria-controls`) so the numbers are available without
  reading bar lengths; an unchanged redraw is skipped, so focus and the open table survive polling.
- Tests: `FrontendChartsTest` (7 tests, both clients). Seven mutations (no redraw skip, lost table state, unquoted CSV,
  no formula guard, export limited to the window, wrong bar width, sort ignored) were each caught.

### Rate-limit client address behind the proxy (checked, no change needed)

The gateway counts requests per client address. Requests pass Traefik, then Nginx, then the gateway:

- Traefik (the pinned v3.8.0 image, checked against a local echo server) replaces a client-sent `X-Forwarded-For` and
  `X-Real-IP` with the address it sees, and drops `X-Forwarded-Prefix`. It passes the standard `Forwarded` header and
  `X-Forwarded-Ssl` through unchanged.
- Nginx appends its peer to `X-Forwarded-For` and always sets `X-Forwarded-Proto` and `X-Forwarded-Host`.
- The gateway (`forward-headers-strategy: framework`, Spring Framework 7.1) reads only the `X-Forwarded-*` family:
  `Forwarded` is ignored, `X-Forwarded-Ssl` only matters without `X-Forwarded-Proto`, and `X-Forwarded-Prefix` is off.
  The client address is the first `X-Forwarded-For` entry, which is Traefik's.

So each client has its own budget, and the headers a client can still send change neither its address nor the
scheme and host of the login redirect. Only Traefik is published; Nginx and the gateway are reachable only on the
Compose network. `ForwardedClientAddressTest` pins this: separate budgets per forwarded client, no fresh budget from a
forged `Forwarded` header, and an unchanged login `redirect_uri`. Turning forwarded-header handling off fails it.

Two limits remain. When the app is reached through an SSH tunnel, as on the test VM, every request comes from the
tunnel's address and all users share one budget; that is acceptable for a single operator. If a load balancer is put in
front of Traefik, Traefik must be told to trust it (`forwardedHeaders.trustedIPs` on the entry point), or every client
will again share the balancer's address.

### 401 and 403 from the security layer carry a body (F6)

The gateway and rag-service answered their own 401 and 403 with an empty body, so a client could only show "Request
failed (403)". Both now write the same JSON as every other API error (`status`, `code`, `detail`, `message`,
`errorId`, `traceId` when a trace is active) with `Content-Type: application/problem+json`, `Cache-Control: no-store`
and `X-Error-ID`. Status codes are unchanged, and a page visit without a session is still redirected to sign in.

- Codes are `AUTHENTICATION_REQUIRED` (401) and `ACCESS_DENIED` (403). A missing or stale CSRF token is a 403 with
  its own text, "Reload the page and try again", which the clients' one automatic retry does not depend on.
- A rejected bearer token keeps the standard `WWW-Authenticate` challenge, with the reason, and gains the body.
- One class, `ApiProblemResponses` in shared-spring-common, serves the gateway's bearer and browser chains and
  rag-service's chain. Where the resource-server handler already covered a case, no second handler was added.
- Tests go through the real chains: anonymous, session without the right, missing and stale CSRF token, valid token
  without full access, and an expired token, in both services. Dropping any handler or path in the gateway fails one.

### The rare gateway test failure inside the JDK HTTP client (looked at, no change)

`SecurityConfigurationIntegrationTest` failed once in about 25 CI runs on `main` (run 50050788597, test
`doesNotCallGithubMembershipForNonBrokerTokens`): the gateway's relay of a `GET /api/limits` to the local stub backend
threw `ResourceAccessException ... NullPointerException: Cannot invoke "jdk.internal.net.http.Http1Exchange$Http1RequestBodySubscriber.request(long)"
because "this.bodySubscriber" is null`. The exception is raised inside the JDK's `java.net.http.HttpClient`, which
Spring Boot picks for the gateway because no other client is on the classpath. It did not reproduce in 15 local runs
under CPU load, and a search found no JDK bug filed for that frame, so the cause is unconfirmed.

Nothing was changed. The one alternative is Apache HttpClient 5 (`spring.http.clients.imperative.factory:
http-components`), and it is not free: its pool defaults to 25 connections in total and 5 per route, and every gateway
request goes to the same route, so concurrent streamed answers and uploads could queue behind each other unless the
pool is sized for it. It also handles the `Host` header differently. That is a production change with its own
verification (the proxy-upload lane and a streaming test) for a flake seen once. If the failure comes back in CI or
in the gateway's logs, start from the pool sizing above.

### Live processing progress on the Files pages

Each file being processed now shows its steps, the name of the running step and live progress, in both clients. The
worker records `progress_done`, `progress_total` and `stage_started_at` on the job (migration V47) under the existing
lease guard; the job list returns them only for a `PROCESSING` job, plus `stageElapsedMillis`. Screening reports its
100,000-character windows and embedding its chunks, so those two steps show a percentage and an estimate of the time
left (`elapsed × remaining ÷ done`); the other steps are single calls, so they show "running" and how long they have
run, never an invented percentage. Design and plan: `docs/superpowers/specs/2026-12-18-live-processing-progress-design.md`
and `docs/superpowers/plans/2026-12-18-live-processing-progress.md`.

- Polling while a job runs is every second (was 3 s); the full refresh of storage and documents stays at about 30 s.
- A poll used to rebuild the file table whenever the job list differed at all. With elapsed time in every job that would
  be every second, so both clients now compare job lists without the three progress fields.
- While a job runs the job list is answered with 200 instead of 304; an idle list is unchanged.
- Not done: a percentage or estimate for the whole file (it needs a stored history of step durations), estimates for
  single-call steps, push updates, and the Assistant page's job panels.

### Answer evidence in the Assistant (redesign roadmap items 1 to 5)

From the benchmark in `docs/gui-redesign-brief.md`: answers in both clients now link numbered citations to visible
source cards, state in one plain sentence how the answer was checked (`executionMetadata.grounding`: `SUPPORTED`,
`NOT_SUPPORTED`, `REUSED`), offer follow-ups (ask only in a cited file, explain in more detail) that fill the question box
without sending it, keep feedback visible with a "Wrong source" report per card, and fold model ids and timings into
"Technical details". The server numbers the passages in the answer context and asks the model to cite them; grounding
is unchanged. Not measured: how the citation rule changes real answers (needs a real-provider evaluation). Design:
`docs/superpowers/specs/2026-12-18-answer-evidence-design.md`.

### Next client redesign, phase 1: side navigation

The owner chose to converge on the Next client and approved a redesign
(`docs/superpowers/specs/2026-12-18-next-client-redesign-design.md`). Phase 1 gives every Next page a left navigation
(Ask, Library, Admin; How it works and the account at its foot) on wide screens and a menu button below 1024 px.
Questions sent from Ask are remembered in the browser, per workspace (at most 50, never sent anywhere), and listed in
the navigation; choosing one only fills the question box. The classic client is unchanged until it is retired.

### Next client redesign, phase 2: source panel and How it works

Clicking a citation, or a source card's "Show in context", opens the passage in its surrounding text with the quote
highlighted: a panel beside the answer on wide screens (the page makes room for it), a sheet from the bottom on phones.
It steps between the answer's sources, shares "Wrong source" with the card, drops a response for a source already left,
and offers Retry when a load fails. The Next client now has its own How it works page in the side navigation.


### Next client redesign, phase 3: Library

In the Next client the Library is one table: filter chips (All, Needs you, Active, Searchable, Failed) with counts,
a status badge per file, a "Next" column with at most one button (Screen, Review, Try again), and the running step with
its progress bar inside the row, updated in place every second without rebuilding the row. The page opens to every
signed-in user for their own workspaces (Nginx now requires full access only for `ops.html`); paper import, the
storage budget and other full-access controls stay hidden for others and the server still enforces them. The budget
moved to Admin. The preparation wizard left Ask: Ask is questions and answers, and its empty state points to the
Library. The classic client is unchanged until it is retired.

### Next client redesign, phase 4: Admin

`/ops` in the Next client is now the Admin page: one long page with six sections in a fixed order (Health, Quality,
Evaluations, Incidents, Budget, Settings), each reachable by a link under Admin in the side navigation (in the phone
menu below 1024 px). The workspace and period selectors stay at the top because they scope Quality, Incidents and
Settings. Metric tiles sit below a "Quality and cost" heading. No API or access change. The classic client is unchanged
until it is retired.

### Next client redesign, phase 5: the switch

The redesigned client is now the only frontend. The directory is `frontend-service` again (it held the classic client
before), the Compose service is `frontend`, and Traefik's main entry point (4443 locally) serves it; the second entry
point 9444 and the `frontend-next` service are gone. The assets the Next client had borrowed moved into
`frontend-service/public` and the `shared-assets.txt` mechanism is removed. Parity: every classic browser test either
has a counterpart for the new client or covered a flow that left on purpose (the Ask preparation wizard, the Files
page's budget panel, the separate Live processing panel, the classic navigation labels), and those were removed. Tests
that mixed both clients now run once. A limited account may open the Library (200) and still gets 403 for Admin. The
Keycloak client still lists the old 9444 redirect URI; it is harmless and can be removed from the realm later. The
integration VM keeps the previous version until it is deployed.
