# Live processing progress: design

Status: approved and implemented. Date: 2026-12-18.

## Intent

When a file is being processed, the person watching should see which workflow steps that file goes through, which one
is running now, and how far along it is, live. The reason is to tell a file that is working from one that is stuck, and
to know roughly when to come back. Today the Next client's Files page shows a row of steps and a seconds counter that
the browser keeps itself (it restarts on reload), and the classic client shows only the text "Processing".

## Goals

- For each file with an active job, show the steps that apply to its current phase, mark finished steps, name the active
  step, and show live progress for it.
- Show real progress only where the work can measure it: screening (in parts) and embedding (in chunks). For the other
  steps show that the step is running and how long it has run, not a percentage.
- For the two measurable steps, show an estimate of the time left, computed from the pace so far.
- Both clients, each in its own look. A refresh about every second while anything is running.

## Non-goals

- A percentage or estimate for the whole file. That needs a stored history of how long each step took; it can be added
  later on top of these fields.
- An estimate for steps that report no partial result (virus scan, Docling text extraction, transcription, saving).
- Pushing updates to the page (server-sent events). Polling the job list is kept.
- Progress inside optional chunk enrichment, and the Assistant page's job panels.
- Any change to job statuses, approval, retry or recovery behaviour.

## Anti-goals

- An invented percentage. If a step cannot measure itself, the page says so.
- A breaking API change, or a heavy increase in database writes.
- Losing the cheap idle polling: a list with no running job must still be answered with 304.

## Constraints

- Project rules: no breaking API change (new response fields are additive, old clients ignore them, new clients cope
  with their absence), both UI designs preserved, workspace boundaries and the approval gate unchanged.
- The pages' Content-Security-Policy is `style-src 'self'`, so no inline style attributes. A native `<progress>`
  element needs none and is accessible by default.
- Job claims are leased and guarded by attempt number; progress writes must use the same guard so a cancelled or
  superseded job stops promptly.

## Approaches considered

- **A. The worker records progress in the job row; the existing job list carries it; the page polls faster
  (chosen).** Small, additive, fits the polling and ETag setup. One small write per measurable piece.
- **B. Push updates over a stream (SSE).** Instant, but needs a new streaming path through Traefik, Nginx and the
  gateway and per-connection limits, for about the same experience. Rejected.
- **C. Guess in the browser from elapsed time.** No server change, but the percentage would be invented and wrong for
  large files. Rejected, it contradicts "real progress".

## Design

### What can report progress

| Step (stage) | Progress |
|---|---|
| Queued, virus scan (`SCANNING`), text extraction (`READING`, `OCR`, `VISUAL_ANALYSIS`, `ORIGINAL_REVIEW`), transcription (`TRANSCRIBING`), saving (`SAVING`) | none; shown as running with elapsed time |
| Screening (`SCREENING`) | parts done of parts total; screening works in windows of 100,000 characters, so a short document is one part and shows no estimate |
| Embedding (`EMBEDDING`) | chunks embedded of chunks total, updated per batch; re-embedding jobs (`REINDEXING`) are not measured |

### Server (rag-service)

- Migration `V47`: `indexing_jobs` gains `progress_done int`, `progress_total int` and `stage_started_at timestamptz`, all
  nullable, with a check that done and total are both null or both set and `0 <= done <= total`, `total > 0`.
  Existing rows are unchanged.
- `IndexingJobStore.updateStage` sets `stage_started_at` and clears the progress only when the stage actually changes
  (embedding calls it once per batch today and must not restart the clock). A new `updateProgress(claim, stage, done,
  total)` makes the same guarded update (job `PROCESSING`, same attempt, `LeaseLostException` otherwise) and records the
  counts. Claiming a job resets all three. Stale values left by other exits (approval wait, completion, failure, retry,
  cancel) are never shown: the read returns them only for a `PROCESSING` job (as built: this masks at read instead of
  clearing at every exit, with the same visible result and far fewer statements to change).
- Embedding: the per-batch `updateStage(EMBEDDING)` becomes `updateProgress(EMBEDDING, chunksEmbeddedSoFar, chunks)`, so
  it adds no writes. Screening: `WindowedScreening` already calls a lease check before each window; it reports
  `(windowIndex, windowCount)` to a new callback and the worker records it when there is more than one window.
- `IndexingJobResponse` gains `progressDone`, `progressTotal` (both `Integer`, null when none) and `stageElapsedMillis`
  (`Long`, computed from the database clock when the job is read, null when no step is running). The existing
  constructors stay, so existing callers and tests compile unchanged. The list and single-job endpoints both carry them.
- Consequence: while a job runs, `stageElapsedMillis` changes on every read, so the job list is answered with 200
  instead of 304. That is acceptable, because something is changing anyway. A list with no running job is unchanged and
  stays at 304.

### Clients (both)

- **Shared pure model**, `progress-model.js`, owned by the classic frontend and listed in the Next client's shared
  assets (and in both service-worker shell lists). It decides, from a job: the phase and its steps, the label of the
  active step, the percentage, and the time left. Each client renders it in its own look.
  - Screening phase (job not yet reviewed): Queued, Virus scan, Reading the file, Screening. The active "Reading the
    file" step is named by what is really running: Docling text extraction, Transcription, Image text recognition,
    Visual analysis or Original review.
  - Indexing phase (job reviewed): Queued, Chunking, Embedding, Saving.
  - Re-embedding jobs: one step, "Re-embedding".
- **Active step row.** Name, then a `<progress>` element. With counts: `value`/`max`, with text such as
  `part 3 of 8 · 38 % · about 40 s left` or `chunk 120 of 480 · 25 % · about 1 min left`. Without counts: an
  indeterminate `<progress>` and `running · 14 s`. Finished steps are ticked, later ones are dimmed.
- **Time left** = `elapsed × (total − done) / done`, shown only when `done ≥ 1`, `total ≥ 2` and `done < total`,
  worded "about" and rounded to seconds, then minutes. The elapsed time shown is the server's value from the latest
  poll (as built: with a poll every second there is no separate browser timer); the bar only moves when the server
  reports progress. Screening reports the windows already done, embedding the chunks already embedded.
- **Where it shows.** Next client: the existing "Live processing" panel, now driven by the model. Classic client: the
  same panel added to the Files page above the library, in the classic styling (my call, see below).
- **Polling.** While any job is queued or processing and the tab is visible, the job list is polled every second (it is
  every 3 seconds today). The full refresh of storage and documents stays at about every 30 seconds, so every tenth poll
  becomes every thirtieth.
- **Accessibility.** The native `<progress>` exposes its value. Only the active step's name sits in a polite live
  region, so a screen reader hears step changes, not every second. No custom animation, so reduced-motion settings are
  respected by the browser's own indeterminate style.
- **Older server.** Missing fields mean "no counts": the step shows as running with the browser's elapsed time.

### Testing

- Server: unit tests for the transition and guard rules of `updateStage` and `updateProgress` (clock kept on repeated
  calls, cleared on every exit, lease lost on a stale attempt); an integration test against Postgres for the migration
  and the columns; worker tests that a multi-window screening and a multi-batch embedding record the expected counts;
  a contract test for the three new fields and that old constructors still serialize.
- Clients: browser tests in both clients for a determinate step, an indeterminate step, the two phases and their step
  lists, a transcription job's step name, the time-left rule (hidden at 0 done, single part and done), the roles and
  values of `<progress>`, polling every second while active and back to idle behaviour afterwards, and an older server
  without the fields. Mutation checks on the new logic, and the frontend asset check for the new shared file.
- Full `./mvnw -B verify`, the frontend lane and the load lane, as for earlier changes.

### Rollout

`V47` is additive and applied by Flyway on start. An older image ignores the new columns, so an image rollback stays
possible. No configuration flag. Deploying to `dev_test_2` and the integration VM is a separate step that needs your
go-ahead.

## Calls I made (change any of these)

- The classic client gets the same live panel rather than a bar inside its table.
- One shared model file for both clients instead of two copies of the logic.
- The time left is computed in the browser from elapsed and counts, not by the server.
- Units: "part" for screening, "chunk" for embedding. Screening shows progress only for more than one part.
- Polling every second, with the full refresh kept at about every 30 seconds.
- A native `<progress>` element rather than a styled `div`.

## Left to the builder

Exact wording and rounding of the labels, the CSS of the panel in each client, the migration number if another lands
first, and how the callback for screening parts is named.
