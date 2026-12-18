# Live Processing Progress Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show, for each file being processed, its workflow steps, the active step's name and live progress (parts of screening, chunks of embedding) with an estimate of the time left, in both clients.

**Architecture:** The worker records progress counts and the step start in `indexing_jobs`; the existing job list returns them (masked unless the job is `PROCESSING`); a pure shared JavaScript model turns a job into steps, a label, a percentage and a time left; each client renders it with a native `<progress>` and polls the job list every second while anything runs.

**Tech Stack:** Java 27 / Spring Boot 4 / JdbcTemplate / Flyway / JUnit 5 + Testcontainers; vanilla JS, Playwright browser tests (`-Pfrontend`).

**Spec:** `docs/superpowers/specs/2026-12-18-live-processing-progress-design.md`

## Global Constraints

- No breaking API change: the three new response fields (`progressDone`, `progressTotal`, `stageElapsedMillis`) are additive; every existing constructor of `IndexingJobResponse` and `IndexingJobStore.IndexingJob` keeps compiling.
- Both UI designs preserved; CSP is `style-src 'self'` (no inline style attributes): use a native `<progress>`, set nothing through `style=`.
- Progress writes use the lease guard of `updateStage` (job `PROCESSING`, same `attempt_count`, else `LeaseLostException`).
- Idle polling stays cheap: a job list with no running job must still be answered with 304.
- Time left = `elapsed × (total − done) / done`, shown only when `done ≥ 1`, `total ≥ 2`, `done < total`; worded "about".
- Poll the job list every 1 s while a job is queued or processing and the tab is visible (3 s today); the full storage/document refresh stays about every 30 s (`fullRefreshEveryPolls` 10 → 30).
- Units: "part" for screening, "chunk" for embedding. Screening reports progress only for more than one window.
- Commit trailer: `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

- A job cancelled or taken over mid-step must stop on its next progress write (lease lost), not keep writing.
- A retried job (second attempt) must not show the previous attempt's counts: claim resets them.
- Progress/elapsed must not leak for jobs that are not `PROCESSING` (awaiting approval, queued, failed): the read masks them.
- A server without the fields (older image) must still render a running step with elapsed time in both clients.
- Time left must never be negative, `Infinity` or shown at `done = 0`, a single part, or `done = total`.

---

### Task 1: Store, migration and lease-guarded progress writes

**Files:**
- Create: `rag-services/rag-service/src/main/resources/db/migration/V47__track_indexing_progress.sql`
- Modify: `rag-services/rag-service/src/main/java/com/begics/rag/store/IndexingJobStore.java`
- Test: `rag-services/rag-service/src/test/java/com/begics/rag/store/FileWorkflowStoresIT.java` (extend)

**Interfaces:**
- Produces: `IndexingJobStore.IndexingJob` gains three trailing components `Integer progressDone, Integer progressTotal, Long stageElapsedMillis` (canonical); the existing 24-argument constructor remains and delegates with three nulls. `IndexingJobStore.updateProgress(Claim claim, Stage stage, int done, int total)`; `updateStage(Claim, Stage)` keeps its signature.

- [ ] **Step 1: Write failing tests in `FileWorkflowStoresIT`:** `updateProgressRecordsCountsAndTheStepStartForTheClaimedJob` (queue a job, claim it, `updateProgress(claim, SCREENING, 2, 8)`; the job read has `progressDone 2`, `progressTotal 8`, `stageElapsedMillis >= 0`); `repeatingTheSameStageKeepsTheStepClockButChangingItRestartsIt` (set `stage_started_at` to an hour ago by SQL, call `updateStage(claim, READING)` again → elapsed still ≥ 3,600,000 ms; `updateStage(claim, SCREENING)` → elapsed < 60,000 and counts null); `claimingAgainResetsProgress` (progress recorded, force `RETRY_WAIT`/requeue by SQL, claim again → counts null); `progressIsHiddenUnlessTheJobIsProcessing` (set status `AWAITING_APPROVAL`/`QUEUED` by SQL keeping the columns → read shows null for all three); `aStaleAttemptCannotWriteProgress` (claim, bump `attempt_count` by SQL → `updateProgress` throws `LeaseLostException`); `progressMustBeConsistent` (done > total, total 0 and negative done each throw `IllegalArgumentException`).
- [ ] **Step 2: Run** `./mvnw -B -q -pl rag-services/rag-service -am verify -Dtest=NONE -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=FileWorkflowStoresIT -Dsurefire.failIfNoSpecifiedTests=false -Djacoco.skip=true`. Expected: compile errors / failures on the new methods.
- [ ] **Step 3: Migration `V47`:** `alter table indexing_jobs add column progress_done integer, add column progress_total integer, add column stage_started_at timestamptz;` plus `check ((progress_done is null) = (progress_total is null) and (progress_done is null or (progress_total > 0 and progress_done between 0 and progress_total)))`.
- [ ] **Step 4: Implement** in `IndexingJobStore`: add the columns to `SELECT_JOB` after `j.chunks_ref` as `case when j.status = 'PROCESSING' then j.progress_done end`, the same for `progress_total`, and `case when j.status = 'PROCESSING' and j.stage_started_at is not null then (extract(epoch from clock_timestamp() - j.stage_started_at) * 1000)::bigint end`; read them in `mapJob` (columns 25–27, `rs.getObject(n, Integer.class/Long.class)`); change the record header and add the 24-arg delegating constructor; `claim` sets `stage_started_at = now(), progress_done = null, progress_total = null`; `updateStage` sets `stage_started_at = case when stage is distinct from ? then now() else stage_started_at end` and clears both counts only when the stage changes (use one statement with the new stage bound twice); `updateProgress` validates (`IllegalArgumentException` for `total < 1 || done < 0 || done > total`, and the same inactive-stage rule as `updateStage`), then makes the guarded update writing `stage`, counts, `updated_at = now()` and the same conditional `stage_started_at`, throwing `LeaseLostException` when no row is updated.
- [ ] **Step 5: Re-run the IT; expected PASS.** Then run `ArchitectureTest` and `IndexingJobWorkerTest` (`-Dtest=...`) to confirm nothing else broke.
- [ ] **Step 6: Commit** (`Record per-step progress and start time on indexing jobs`).

### Task 2: API fields

**Files:**
- Modify: `rag-services/shared-libs-and-api/src/main/java/com/begics/rag/contract/ApiModels.java`, `rag-services/rag-service/src/main/java/com/begics/rag/preparation/IndexingJobService.java`
- Test: `rag-services/shared-libs-and-api/src/test/java/com/begics/rag/contract/SharedContractCoverageTest.java` (extend), `rag-services/rag-service/src/test/java/com/begics/rag/preparation/IndexingJobServiceTest.java` (find the test class that covers `toResponse`/list; extend it)

**Interfaces:**
- Consumes: Task 1's `IndexingJob.progressDone()/progressTotal()/stageElapsedMillis()`.
- Produces: `ApiModels.IndexingJobResponse` canonical gains trailing `Integer progressDone, Integer progressTotal, Long stageElapsedMillis`; the previous 18-argument form and the 16-argument form remain as constructors.

- [ ] **Step 1: Write failing tests:** a contract test that serializes an `IndexingJobResponse` with `progressDone 3, progressTotal 8, stageElapsedMillis 12500` and finds those three JSON properties, and that the old 16-argument constructor yields `null` for all three; a service test that `list`/`get` copy the three values from the store job.
- [ ] **Step 2: Run them; expect FAIL.**
- [ ] **Step 3: Implement** the record change and map the three values in `IndexingJobService.toResponse`.
- [ ] **Step 4: Run the tests plus `ApiContractTest`; expect PASS. Step 5: Commit** (`Return per-step progress in the indexing job list`).

### Task 3: Worker reports screening parts and embedding chunks

**Files:**
- Modify: `rag-services/rag-service/src/main/java/com/begics/rag/preparation/WindowedScreening.java`, `IndexingJobWorker.java`, `LocalDocumentIndexer.java`
- Test: `WindowedScreeningTest.java`, `IndexingJobWorkerTest.java`, `LocalDocumentIndexerTest.java` (all under `rag-services/rag-service/src/test/java/com/begics/rag/preparation/`)

**Interfaces:**
- Consumes: `IndexingJobStore.updateProgress(Claim, Stage, int, int)` from Task 1.
- Produces: `WindowedScreening.screen(String text, WindowListener listener)` with `interface WindowListener { void beforeWindow(int windowsDone, int windowCount); }`; the existing `screen(String, Runnable)` delegates to it.

- [ ] **Step 1: Write failing tests:** `WindowedScreeningTest.reportsEachWindowWithTheTotalCount` (text of `MAX_WINDOW + 1_000` chars → listener called with `(0, 2)` then `(1, 2)`; short text → `(0, 1)`; a text exactly `MAX_WINDOW` chars → `(0, 1)`); `IndexingJobWorkerTest` (or a new `IndexingJobWorkerProgressTest`): a two-window screening calls `jobs.updateProgress(claim, SCREENING, 0, 2)` and `(…, 1, 2)` and never for a single window, which still calls `requireLease`; `LocalDocumentIndexerTest`: indexing `N` chunks in batches calls `updateProgress(claim, EMBEDDING, k·batch, N)` before each batch with a final stage change to `SAVING`, and no longer calls `updateStage(EMBEDDING)`.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.** Window count = `1 + ceil(max(0, length − MAX_WINDOW) / (MAX_WINDOW − OVERLAP))` computed up front; the listener runs where `beforeEachCall` ran. In `IndexingJobWorker.screenAndAwaitApproval` pass a listener that calls `jobs.updateProgress(claim, SCREENING, done, count)` when `count > 1`, else `jobs.requireLease(claim)`. In `LocalDocumentIndexer.embedInBatches` replace the per-batch `updateStage(EMBEDDING)` with `jobs.updateProgress(claim, EMBEDDING, start, chunks.size())`.
- [ ] **Step 4: Run the three test classes, `IndexingJobWorkerOutcomesTest` and `DocumentIngestionPipelineTest`; expect PASS. Step 5: Commit** (`Report screening parts and embedding chunks as they complete`).

### Task 4: Shared progress model (pure JavaScript)

**Files:**
- Create: `frontend-service/public/progress-model.js`
- Modify: `frontend-next-service/shared-assets.txt`, both `sw.js` SHELL lists, both `files.html` (script tag before `files-progress.js`/`files.js`), `scripts/testing/check-frontend-assets.py` if it lists assets
- Test: `tests/rag-evaluation/src/test/java/com/begics/ragevaluation/FrontendProgressModelTest.java`

**Interfaces:**
- Produces: global `ProgressModel` frozen object with `describe(job) → { phase, steps: [{ key, label, state: "done"|"current"|"todo" }], active: { label, determinate: boolean, done, total, unit, percent, elapsedMillis, remainingMillis } | null }`, `formatRemaining(ms) → string`, `formatElapsed(ms) → string`. `phase` is `"screening"`, `"indexing"` or `"reembedding"`.

- [ ] **Step 1: Write failing browser test** (page at `/files`, `page.evaluate` against `ProgressModel`): screening-phase steps are `Queued, Virus scan, Reading the file, Screening` and indexing-phase steps `Queued, Chunking, Embedding, Saving` (phase decided by `reviewedAt` set); stage names `READING→"Docling text extraction"`, `TRANSCRIBING→"Transcription"`, `OCR→"Image text recognition"`, `VISUAL_ANALYSIS→"Visual analysis"`, `ORIGINAL_REVIEW→"Original review"` as the active label of the "Reading the file" step; `{stage:"EMBEDDING", progressDone:120, progressTotal:480, stageElapsedMillis:30000}` → `percent 25`, `remainingMillis 90000`, unit `chunk`; `{stage:"SCREENING", progressDone:3, progressTotal:8}` unit `part`; `remainingMillis` is null for done 0, total 1, done = total, missing fields, and never negative; `formatRemaining(40000)` is `"about 40 s"`, `formatRemaining(90000)` `"about 2 min"` (round to nearest minute from 90 s), `formatRemaining(5000)` `"a few seconds"`; a `REINDEXING` job gives phase `reembedding` with one step `Re-embedding`.
- [ ] **Step 2: Run** `./mvnw -B -q -pl tests/rag-evaluation -Pfrontend test -Dtest=FrontendProgressModelTest -Dsurefire.failIfNoSpecifiedTests=false`; expect FAIL.
- [ ] **Step 3: Implement `progress-model.js`** as an IIFE exposing `window.ProgressModel` (same style as `api-client.js`); register the asset in both service workers and the Next client's shared list; run `python3 scripts/testing/check-frontend-assets.py` (expected OK).
- [ ] **Step 4: Run the test; expect PASS. Step 5: Commit** (`Add the shared processing progress model`).

### Task 5: Next client panel and polling

**Files:**
- Modify: `frontend-next-service/public/files-progress.js`, `files.js`, `files.css`, `files.html` (panel keeps its ids)
- Test: `tests/rag-evaluation/src/test/java/com/begics/ragevaluation/FrontendLiveProgressTest.java`

**Interfaces:**
- Consumes: `ProgressModel.describe`, `formatRemaining`, `formatElapsed` (Task 4). `renderLiveProgress(jobs)` keeps its name and call sites.

- [ ] **Step 1: Write failing browser tests** (route `**/api/indexing-jobs` with jobs, Next client only here; Task 6 repeats for classic): a determinate embedding job shows the file name, the four indexing-phase steps with `Chunking` done and `Embedding` current, a `<progress>` with `value 120`, `max 480` and the text `chunk 120 of 480 · 25 % · about 2 min left` (the wording `formatRemaining(90000)` returns); a screening job without counts shows an indeterminate `<progress>` (no `value` attribute) and `running · 14 s`; an older-server job (no new fields) shows the same running text; the step name is in an element with `aria-live="polite"` and the progress element has no live region; the job list is requested again about one second after a running job's poll (use `page.clock` or a bounded wait and count requests) and not after the list is idle.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.** Render each active job as: file name, ordered step list from `describe(job).steps` (`data-state`, `aria-current="step"` on the current one), then the active row (label, `<progress>`, text). Keep elapsed ticking on the browser clock between polls by storing receipt time per job id; remove `stageSeen`. Set the poll timeout in `schedulePolling` to `1_000` and `fullRefreshEveryPolls` to `30`. Add minimal CSS reusing the panel's variables.
- [ ] **Step 4: Run; expect PASS; run the full `FrontendFilesSmokeTest` and `FrontendUserJourneyTest`. Step 5: Commit** (`Show live step progress on the Next Files page`).

### Task 6: Classic client panel and polling

**Files:**
- Modify: `frontend-service/public/files.html` (new `#live-progress` panel above the library, same ids as Next), `files.js`, `files.css`; create `frontend-service/public/files-progress.js` (classic-owned renderer) and add it to the classic `sw.js` SHELL
- Test: extend `FrontendLiveProgressTest` to run against both `baseUrl` and `nextBaseUrl`

**Interfaces:**
- Consumes: Task 4's model; `renderLiveProgress(jobs)` (same name as in the Next client).

- [ ] **Step 1: Extend the browser tests to both origins** (the same assertions as Task 5, plus: the panel is hidden when no job is active; the classic polling rate is 1 s while active).
- [ ] **Step 2: Run; expect FAIL on the classic origin.**
- [ ] **Step 3: Implement** the classic renderer in its own file with classic styling, call `renderLiveProgress(currentJobs)` wherever the classic page applies a fresh job list (`refreshData` and its job-only poll), set its poll timeout to `1_000` and the full-refresh cadence to about 30 s.
- [ ] **Step 4: Run both origins; expect PASS; run `sh scripts/testing/test.sh frontend`. Step 5: Commit** (`Show live step progress on the classic Files page`).

### Task 7: Verification, mutation checks and docs

**Files:**
- Modify: `docs/superpowers/specs/2026-12-18-live-processing-progress-design.md` (the "clears all three columns on every exit" line → read-masking), `docs/optimization-report.md` (short section), `rag-services/rag-service/README.md` (job fields)

- [ ] **Step 1: Mutation checks** (restore from memory after each, as for earlier features): drop the lease guard in `updateProgress`; keep stale counts on claim; remove the read mask; drop the `done ≥ 1` rule; remove `data-state`/`aria-current`; switch both poll intervals back to 3 s; remove one client's `ProgressModel` use. Every mutant must be killed by a test; add a test for any survivor.
- [ ] **Step 2: Full checks:** `./mvnw -B verify`, `sh scripts/testing/test.sh frontend`, `sh scripts/testing/test.sh load`, `git diff --check`. Expected: all green, coverage gates met.
- [ ] **Step 3: Screenshots** of both clients with a determinate and an indeterminate job (temporary test, deleted afterwards) and a visual check.
- [ ] **Step 4: Docs** as listed, then commit (`Document live processing progress`). Deployment to `dev_test_2` and the VM is a separate step that needs a go-ahead.
