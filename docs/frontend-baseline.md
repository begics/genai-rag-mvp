# Frontend baseline: classic and next clients

Workstream 1 of [optimization-plan.md](optimization-plan.md), measured on main `92b1b6b` with the
opt-in `FrontendBaselineTest` (`RAG_FRONTEND_BASELINE=1 ./mvnw -B -pl tests/rag-evaluation -Pfrontend
test -Dtest=FrontendBaselineTest`). Each cell is the median of five loads in headless Chromium on one
machine (Apple M5 Pro).

## What this measures and what it does not

Both clients are served the way the image overlay merges them (next first, legacy fallback) against the
stubbed same-origin backend. That covers requests, transferred bytes, DOM size and browser time.
It does **not** cover: real API latency (the stub answers in well under a millisecond, so there is no
p50/p95 here), PostgreSQL queries, RustFS list pages, provider calls, Nginx compression or caching
headers, the service worker's warm cache, a real network, or real devices. "Ready" is the time from
navigation start until the page's own state is loaded (authenticated and storage present on Files and
Assistant); on Ops and the guide it is not a reliable readiness signal and should be ignored. Narrow
(375 px) and desktop (1280 px) runs gave identical counts and times, so only layout, which this test does
not judge, differs. The user journeys of the plan (sign-in, upload, review, approve, search, ask, feedback,
delete) were not scripted here; the existing smoke tests cover their behavior, not their cost.

## Page loads (3-file stub library)

| Page | Client | Requests (API) | Transferred | DOM nodes |
|------|--------|---------------:|------------:|----------:|
| Assistant | classic | 22 (8) | 136 KB | 266 |
| Assistant | next | 24 (8) | 157 KB | 300 |
| Files | classic | 20 (8) | 105 KB | 279 |
| Files | next | 23 (8) | 115 KB | 253 |
| Ops | classic | 23 (11) | 94 KB | 375 |
| Ops | next | 27 (13) | 105 KB | 593 |
| How it works | classic | 8 (1) | 58 KB | 235 |
| How it works | next | 8 (1) | 63 KB | 235 |

Bytes are uncompressed response bodies. Load-event time was 22 to 39 ms for every page and client, too
close to the timer resolution to compare.

## Larger libraries (desktop)

| Library | Page | Client | API bytes | DOM nodes | Ready |
|--------:|------|--------|----------:|----------:|------:|
| 200 | Files | classic | 85 KB | 3,825 | 55 ms |
| 200 | Files | next | 85 KB | 1,423 | 55 ms |
| 200 | Assistant | classic | 126 KB | 1,968 | 55 ms |
| 200 | Assistant | next | 126 KB | 2,067 | 55 ms |
| 2,000 | Files | classic | 852 KB | 36,225 | 64 ms |
| 2,000 | Files | next | 852 KB | 12,223 | 59 ms |
| 2,000 | Assistant | classic | 1,261 KB | 17,568 | 60 ms |
| 2,000 | Assistant | next | 1,261 KB | 18,267 | 57 ms |

`renderFiles()` on the Files page (median of five calls, after the change in #69):

| Library | classic | next |
|--------:|--------:|-----:|
| 200 files | 2.8 ms | 1.2 ms |
| 2,000 files | 17.5 ms | 6.5 ms |

Polling: with 200 or 2,000 files and one file in PROCESSING, the Files page made 15 API requests in
10 seconds in both clients, and each refresh fetches storage, jobs and documents again.

After job-only polling (same test, same stub): 3 API requests in 10 seconds in both clients, at 200 and
2,000 files. The timer poll now reads `/api/indexing-jobs` only; a job that appears, disappears or
changes status triggers a full refresh, and every 10th poll is a full refresh as a safety net. This is
the request count against a stub. The saved bytes (about 852 KB per Files refresh at 2,000 files, less
the jobs list) were not re-measured and no real latency was involved.

After row-level diffing, `renderFiles()` on repeated renders of the same data (the baseline's
measurement loop, so every row is served from the row cache) measured: 200 files 0.3 ms in both clients;
2,000 files 2.2 ms classic and 0.9 ms next, against 17.5 and 6.5 ms before. The first render of a
library, and the render of any row that changed, still builds every needed row in full. The 2,000-file
DOM node count is unchanged, because the same rows exist. Median of the same runs on one machine, stub
data, no real browsers or devices.

After the Files table window (first 100 matching files, "Show 100 more" on request), same stub and
machine: 2,000 files give 2,027 DOM nodes classic and 2,037 next on the Files page, against 36,225 and
12,223 before; `renderFiles()` at 2,000 files 0.3 ms classic and 0.5 ms next. The API payload is not
changed by this (still about 852 KB per Files load at 2,000 files), and the Assistant page's file list
still renders every file.

After the Assistant stored-files window (first 50 files, "Show 50 more" on request): 2,000 files give
5,870 DOM nodes classic and 6,569 next on the Assistant page, against 17,568 and 18,267 before. The
rest is most likely the "Indexing and review" job list, which still renders every job: the baseline
fixture makes one job in three await approval, about 667 jobs at 2,000 files. That attribution was not
verified, and the job list is not windowed. The API payload (1,261 KB) is unchanged.

## Observations

- The two clients make the same number of API calls on Files and Assistant (8 per load); Ops differs
  (11 classic, 13 next).
- API payload grows linearly, about 0.43 KB per file for the three list endpoints; at 2,000 files one
  Files load moves 852 KB and the Assistant page 1,261 KB, because it also lists indexing state.
- The classic Files table creates about 2.7 times as many DOM nodes per file as the next one (18 versus 6
  at 2,000 files) and renders about 2.7 times slower. The cause was not investigated.
- The Assistant page renders the whole file list in both clients (about 9 nodes per file at 2,000
  files), with no pagination or virtualization.
- Request counts, not timings, are the stable signal here. All timings are tiny because the data is
  local and synthetic.

## What this does not justify

No frontend change is recommended from this baseline alone. It shows where the cost grows (payload and
DOM size with library size, three list requests per poll) but not that any of it is felt by users on a
real network. The deferred items of the plan (job-only polling, row-level updates, pagination) still
need measurements on a real deployment, including compressed transfer sizes and real API latency.

## Do the new tests fail when the behaviour breaks? (mutation check)

Each row breaks one behaviour in the served client code, runs the matching test class, and restores the file.
"Killed" means at least one test failed. The script was a throwaway; the list is reproduced here so it can be repeated.

| Broken behaviour | Client | Test class | Result |
|---|---|---|---|
| A job status change no longer triggers a full refresh | classic, next | FrontendFilesSmokeTest | killed, killed |
| The row cache never hits (every row rebuilt) | classic, next | FrontendFilesSmokeTest | killed, killed |
| The Files table shows every row instead of a window of 100 | classic, next | FrontendFilesSmokeTest | killed, killed |
| The stored-files list shows every file instead of 50 | classic, next | FrontendAssistantSmokeTest | killed, killed |
| A late answer for the workspace just left is applied | classic, next | FrontendUserJourneyTest | killed, killed |
| A slow refresh blocks the next workspace's refresh | classic, next | FrontendUserJourneyTest | killed, killed |
| `X-Workspace-ID` is never sent (shared api client) | both | FrontendUserJourneyTest | killed |
| The new-file scope is not applied after preparation | next | FrontendUserJourneyTest | killed |
| Bulk approvals are not counted | both | FrontendUserJourneyTest | killed |
| The search focus indicator is removed | classic | FrontendAccessibilityDepthTest | killed |
| The selection survives a workspace switch | classic | FrontendUserJourneyTest | **survived**, then killed |
| A reload loses the saved preparation job and source | next | FrontendUserJourneyTest | **survived**, then killed |

Two mutations survived, and both were weaknesses in the tests, not in the code:

- The Files library prunes a selection to the keys it knows, so a missing reset went unnoticed while the two
  stub workspaces used different keys. A new test gives both workspaces the same key, and the mutation is killed.
- In an empty workspace the Next assistant opens in preparation mode and adopts any job awaiting approval, so a
  reload came back to the review step even without the saved state. A new test prepares a second file in a
  workspace that already has a searchable file, where only the saved state can restore the run, and the mutation
  is killed.

Limits: 12 behaviours, one mutation each (one per client where the code is separate). It does not prove the
suites catch every regression.
