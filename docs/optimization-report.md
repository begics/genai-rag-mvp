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
