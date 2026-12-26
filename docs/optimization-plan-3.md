# Optimization plan, round 3: source, tests, use cases, GUI and UX

Status: proposal, 2026-12-24, on `main` at `16a905e`. Done since: A1–A9, T2, C1, C2 and C8 (see their rows), each code
change with a test that failed before it; the rest is open. Earlier rounds:
[round 1](optimization-plan.md), [round 2](optimization-plan-2.md).

## How this was produced

A read-only analysis in parallel: seven specialist reviews (backend code, test suite, frontend code, GUI/UX, use and
business cases against the implementation, RAG performance and cost, security and operations), a `code-review` pass
on the backend hotspots (`generation/`, `RateLimitFilter`), measured metrics, and the `decision-prompts` frameworks
(Pre-Mortem, 80/20, Decision Matrix) for the ranking. Findings marked **verified** were re-checked in the code for
this document; the others are cited with their evidence and should be confirmed when worked on.

### Headline metrics

| Area | Measure |
|---|---|
| Backend | 25.2k lines main Java (rag-service 21.8k in 264 files); largest classes `IndexingJobStore` 653, `DocumentUploadService` 553, `InfomaniakAiModels` 460, `GroundedGenerator` 447 lines |
| Tests | 185 unit, 33 integration, 35 browser test classes; 2,347 test runs; 46 Python tests; 12 live suites (10 paid) |
| Coverage | rag-service 93.8 % line / 80.9 % branch (gate 93 / 80.5: 0.4 points headroom); shared modules 66.7–71.4 % branch, ungated; browser JS 82 % |
| CI | 4–5 min; critical path is the browser lane (276 s, one class at a time, 24 s of fixed waits) |
| Frontend | 54 files, 13.2k lines, 590 KB; Ask page 25 asset requests, 168 KB JS + 129 KB CSS raw; `theme-dark.css` 61 KB loaded by every page |
| Change rate | 204 commits since 2026-12-15; hottest files `files.js`, `files.html`, `assistant.css`, `assistant.js`, `sw.js`, `ApiModels`, `application.yml`, `GroundedGenerator` |
| Live evidence | 60–62 of 63 correct per run (ceiling); one arm varies by ±2 questions; sign tests p = 1.0; corrective second search rescued 0 answers in every recorded run |

## Pre-Mortem: six months on, the project failed. Why?

| # | Most likely root cause | Probability | Cheap mitigation to start this week |
|---|---|---|---|
| 1 | **The thesis evidence does not hold.** RQ1 has only arms A3, R and D live (A0, A1, A2, A4, H never ran); results sit at the ceiling; RQ2 has no dev/test split; RQ3 rests on 14 fairness pairs and 8 injection cases. | High | Run A0–A4 three times each, interleaved, on the 200-case `grounding-v1` set plus version-conflict cases (§D1); add a split field to the golden sets (§D2). |
| 2 | **Data is lost on the VM.** Backups are manual and taken only before migrations; no restore was ever rehearsed; `release-integration-test.sh --reset` deletes volumes without a backup. | Medium | A nightly `pg_dump` and RustFS mirror off the VM, a monthly restore drill, and a release script that dumps first and refuses `--reset` without a fresh backup (§B2). |
| 3 | **An account takeover or a cost blow-out.** The full-access admin signs in with a password only, the same as the Keycloak master admin, with no brute-force protection; nothing caps provider spend; on the VM all users share one tunnel address, so per-IP limits are per-everyone. | Medium | Separate passwords, brute-force detection, OTP for ADMIN, block `/admin` at Traefik (§B1); per-user limits and a daily cap on paid routes with automatic suspension at a spend threshold (§B3). |
| 4 | **Users do not trust or finish the core journey.** Approval sits above the evidence, screening is an extra manual click, a busy provider ends in a dead-end error, and Ask offers seven overlapping controls. | Medium | The four small UX fixes in §A6 and §C1–C2. |
| 5 | **Changes slow down and regressions slip through.** Feature sprawl (31 catalogs, duplicate catalog/import code, nine constructors per bean, a generated 61 KB dark theme, globals shared across scripts), stale live browser tests (last passed 2026-12-04) and focus checks of the kind that already flaked. | Medium | The freeze list (§F), retrying focus assertions (§T2), and refactoring only what a change touches (§E). |

## 80/20: the few changes that carry most of the value

Ranked by value for effort. "S" is under half a day, "M" one to three days.

| # | Change | Why it matters | Effort |
|---|---|---|---|
| 1 | Close the MCP `catalog_search` gap (§A1) | Members without full access can use catalogs through MCP, also in read-only mode (**verified**) | S |
| 2 | A verified answer must not fail on a diagnostics write (§A2) | A database hiccup turns a paid, checked answer into a 500 | S |
| 3 | Make the rate limiter fail open and bounded (§A3) | 10,000 tracked keys lock out every new user; asset requests eat the API budget | S |
| 4 | Stop the service worker reloading open tabs; version the assets (§A4) | Every deploy kills streaming answers and uploads; old and new scripts mix for an hour (**verified**) | S |
| 5 | Automated backups with a restore drill (§B2) | The only irreversible risk in this list | M |
| 6 | Admin sign-in hardening and a spend cap (§B1, §B3) | Removes the two ways one person can take over or run up the bill | M |
| 7 | Approval below the findings; a retry button on 503; Library link for every member (§A6, §C1) | The safety gate is read before it is passed; no dead ends (**verified** for the link) | S |
| 8 | Corrective retrieval: no second rerank in `merge`, capped candidates (§P1) | 1–5 s and 2–4 calls saved on every question that searches again; it has rescued nothing so far | S |
| 9 | Browser tests in two forks, retrying focus checks (§T1, §T2) | 1.5–2 min off each CI run; removes the next likely flaky tests | S |
| 10 | RQ1 runs A0–A4 ×3 on a larger set; RQ2 split (§D1, §D2) | The thesis's primary question gets an answer | M |

Items 1–4, 7 and 9 together fit in about two days and remove every verified defect and dead end found.

## Decision Matrix: which theme first?

Priorities and weights (single developer, thesis deadline): user trust and safety 0.30, thesis value 0.25, risk
reduction 0.25, effort (10 = least) 0.20. Scores 1–10.

| Theme | Trust | Thesis | Risk | Effort | Weighted |
|---|---|---|---|---|---|
| A Verified defects and quick fixes | 8 | 4 | 8 | 9 | 0.3·8 + 0.25·4 + 0.25·8 + 0.2·9 = **7.20** |
| B Security and operations hardening | 7 | 2 | 9 | 6 | 2.10 + 0.50 + 2.25 + 1.20 = **6.05** |
| D Thesis evidence | 5 | 10 | 5 | 4 | 1.50 + 2.50 + 1.25 + 0.80 = **6.05** |
| C Core-journey UX | 9 | 3 | 4 | 6 | 2.70 + 0.75 + 1.00 + 1.20 = **5.65** |
| P Performance and cost | 5 | 6 | 3 | 7 | 1.50 + 1.50 + 0.75 + 1.40 = **5.15** |
| E Maintainability refactors | 3 | 2 | 6 | 3 | 0.90 + 0.50 + 1.50 + 0.60 = **3.50** |

**Order: A, then B and D, then C, P, E.** B and D tie: B first if the VM holds anything that cannot be recreated, D
first if the thesis deadline is close. D overtakes A if the thesis weight rises above about 0.40 (for example in the
last month before submission); E only wins if a large feature is planned in the code it would clean up.

## Findings by theme

### A. Verified defects and quick fixes

| ID | Finding | Evidence | Change | Effort |
|---|---|---|---|---|
| A1 | MCP `catalog_search` has no full-access or operating-mode check (**verified**) | `McpController.java:82-90,131-137`; `/api/mcp` is a member route (`ApiAccessPolicy.java:18`); `OperatingModeFilter.java:23` matches only `/api/catalog/.*` | Check `ROLE_FULL_ACCESS` and the mode inside the tool; hide it from `tools/list` for other members; tests for both | S  **Done:** MCP checks full access and the operating mode for `catalog_search` and lists it only for full access. |
| A2 | Diagnostics are written synchronously inside the answer's `try`, before caching; a failed write fails the answer | `GroundedGenerator.java:214` (code review); `QueryDiagnosticsStore.save` deletes then inserts | Record best-effort (log on failure), cache first; later move the write after the response (§P8) | S  **Done:** the answer is cached first; a failed diagnostics write is counted (`rag.diagnostics.failures`) and logged. |
| A3 | Rate limiter: refuses every new client at 10,000 keys; sweeps the whole map on each request when full; counts non-API and already-refused requests in the global budget | `RateLimitFilter.java:60,64,91` (code review) | Bounded LRU (Caffeine) that admits when full; sweep once per window; count only `/api` and only admitted requests | S  **Done:** new clients are admitted untracked when the table is full; sweeps once per window and every 128 requests; a refused route request no longer uses the global budget. Non-API requests still count, by design (nginx serves static assets itself). |
| A4 | Service worker calls `skipWaiting()` on install and the page reloads on `controllerchange` (**verified**); assets cached 1 h without version | `sw.js:22`, `pwa.js:71-75`, `nginx/default.conf` | Let the update banner trigger `skipWaiting`; stamp `?v=<build id>` (the Dockerfile already computes it) and serve assets `immutable` for a year | S  **Done:** the page offers a reload instead of reloading itself (the worker still activates at once to clear old caches); assets carry `?v=<content hash>` and are served `immutable`. |
| A5 | Library polling stops for good after one failed request; a failed answer stream is never cancelled | `files.js:347-352,408-413`; `assistant-answers.js:52-77` | Reschedule with backoff; `reader.cancel()` on error | S  **Done:** polling retries after 2, 4 … 30 s and resets on success; a failed answer stream is cancelled. |
| A6 | The Library link is hidden from members without full access, though the Library is for every signed-in member (**verified**) | `index.html:39`, `files.html:49` (`data-full-access`); comment at `files.js:465` | Show the link to every signed-in member | S  **Done:** the Library link is shown to every signed-in member; Admin stays full-access. |
| A7 | Cache hits rebuild the answer metadata and drop the retry outcome and standalone question (**verified**); the cache key ignores the retry mode | `GroundedGenerator.java:196-201,190` | Copy the cached metadata (`toBuilder`); add the retry mode to the cache key | S  **Done:** cache hits copy the cached metadata; the retry setting is part of the cache key. |
| A8 | A document deleted between retrieval and generation gives a 500 | `GroundedGenerator.java:390` | Drop the missing passages or return no-evidence | S  **Done:** passages of a document no longer in the workspace are left out and counted (`rag.generation.missing_documents`); none left gives the not-supported answer without a model call. |
| A9 | Documentation contradicts itself: Compare "removed" (HANDOFF) but present; "Files admin-only" vs every member; chats and memo are browser-only but read as persistent | `HANDOFF.md:12-18`, `chat-store.js`, `memo.js` | One alignment pass; say "in this browser" | S  **Done:** HANDOFF and README aligned (Library for every member, today's Compare, chats and memo kept in the browser). |

### B. Security and operations

| ID | Finding | Evidence | Change | Effort |
|---|---|---|---|---|
| B1 | Full-access admin = password login with the Keycloak master admin password; no brute-force protection; the admin console is reachable on the auth host | `AccessAuthorityMapper.java:10-13`, `admin-init.sh:5-7,25-30`, `rag-realm.json`, Traefik `dynamic.yml:9-15` | Separate passwords; brute-force detection and events; OTP or WebAuthn for ADMIN; block `/admin` or use `KC_HOSTNAME_ADMIN` | S–M  **Done:** brute-force detection in both realms, login and admin events, `KEYCLOAK_REALM_ADMIN_PASSWORD`, checked by `test-keycloak-init.sh` in CI. OTP and moving the admin console are owner actions (operations.md). |
| B2 | Backups manual, no restore drill; `--reset` without backup | `operations.md:3-5,167-172`; `release-integration-test.sh:40-43` | Nightly dump and RustFS mirror off the VM with retention; monthly restore drill; dump before every release | M  **Done:** `scripts/ops/backup.sh` runs before every VM release (a failed backup stops it; `--reset` cannot skip it), with retention and a disk check; `restore-drill.sh` and `fetch-backup.sh`. A schedule and an off-VM destination are owner decisions. |
| B3 | No spend cap; limits keyed on the client address, shared by every user behind the VM tunnel | `operations.md:27-33`; `RateLimitFilter.java:63,128-133` | Per-user limits on paid routes; a hard daily per-user cap; automatic SUSPENDED at a monthly threshold | M  **Done:** limits per signed-in account, 200 questions a day for accounts without full access, and an optional spend guard that suspends once a month (`RAG_SPEND_SUSPEND_AT_CHF`, off by default). |
| B4 | The app uses the Postgres superuser, which owns the migrations and the audit table | `compose.yaml:117-119,268-270` | A migration owner and a runtime role without DDL, INSERT/SELECT only on `audit_events`; publish the chain head outside the database | M  **Done:** the application runs as `rag_app` (no DDL, insert and select only on `audit_events`); its password is derived, so nothing new to configure. The chain head goes to the log hourly and to every backup manifest, which also checks the previous one. Since 2026-12-25 rag-service and extractor-service also have their own RustFS accounts instead of the root key. |
| B5 | One flat network; Docling (parses untrusted files) unhardened; Redis without auth; RustFS root key shared by three services; the whole `.env` loaded into two services | `compose.yaml` 187-231, 259-260, 272-273, 355-356 | Edge/app/parse networks (parse `internal`); `cap_drop`, `read_only`, `no-new-privileges` for Docling; Redis ACL; per-service S3 users; explicit variables instead of `env_file` | M  **Done, except per-service S3 users:** networks edge, app, parse and cache (the last two internal); Docling and Redis read-only, without capabilities; a Redis rule limited to the cache's keys and commands instead of a password; listed variables instead of `env_file`, checked by a test that also found eight settings never passed on. S3 users need a RustFS admin client, a new download that is not approved yet. |
| B6 | No alerting; tracing off on the VM; container logs unbounded | `operations.md:95`; release script; no `logging:` in compose | Prometheus and Alertmanager (or Uptime Kuma) on health, 5xx, indexing failures, spend, disk, backup age; log rotation defaults | M  **Partly done:** log rotation for every service, and `scripts/ops/watch.sh` (containers, 5xx, indexing, spend, mode, disk, backup age, optional webhook). Not scheduled: owner's decision. No Prometheus or Uptime Kuma, which would be another service to run. |
| B7 | The gateway runs platform threads while streams may stay open 600 s | security-service `application.yml`; nginx `default.conf:51-58` | Virtual threads in security-service; `limit_conn` on `/api/`; a per-user concurrent-stream limit | S  **Done:** virtual threads in the gateway; nginx refuses more than 150 open API connections with a JSON 429 (one ceiling for the app, because every request comes through the reverse proxy). |
| B8 | Images built on the VM from source; no image or dependency scanning; actions pinned by tag | release script; `ci.yml:26,29` | Build and scan in CI, deploy by digest; pin actions by SHA | M  **Done as far as wanted:** CI publishes the images it tested to `ghcr.io`, and the VM runs exactly those, by digest ([operations](operations.md)). The owner decided against an image scanner and against pinning the actions by commit (2026-12-25). |

Lower: Keycloak on its development database (`KC_DB` unset), no HSTS, GitHub admission without timeouts, S3 key
prefix check without `..` rejection, shared redirect URIs across environments, `/actuator/metrics` open to any token.
Already good: SSRF-safe fetcher with redirect checks, `SafeXml`, EPUB limits, magic-byte and ClamAV checks,
sandboxed original PDFs, a frontend without HTML sinks under a strict CSP, digest-pinned non-root images.

### C. Core-journey UX

| ID | Finding | Where | Change | Effort |
|---|---|---|---|---|
| C1 | Approve sits above the screening findings; one click approves without reading | `files-detail.js:39-61` before `:67-69` | Header, then "Screening findings (N)", then a decision bar "Approve and make searchable" / "Reject" at the bottom | S  **Done:** findings first, then "Your decision" with "Approve and make searchable" and "Reject". |
| C2 | A busy or unreachable provider is a dead end in Ask; Compare calls every 503 "Paused by the operator" | `assistant.js:487-512`, `api-client.js:24-28`, `compare.js:125` | "The AI service is busy right now. Your question is kept." with Try again and the `Retry-After` countdown; the reference under Details; "paused" only when the mode says so | S  **Done:** Try again with the `Retry-After` countdown; "paused" only for an operating-mode pause. |
| C3 | Screening is a manual step after upload; files leave the "Needs you" view while running | `files-upload.js:149`, `files-library.js:259-262,489-498` | Screen automatically after upload and import (default on); an "In progress" group; "2 files ready for review" **Done 2026-12-25:** on by default with a checkbox under the drop zone; also for papers imported from Ask | M |
| C4 | Seven overlapping scope and depth controls in Ask; a follow-up writes into a hidden filter that sticks | `index.html:100-164`, `answer-evidence.js:493-499` | One row of removable scope chips; presets as a segmented control with visible one-line descriptions; Agent folded into Deep **Done 2026-12-25:** chips for files and file type; the hidden name filter and the Agent switch are gone; Auto no longer calls the planner unless it chooses Deep | M |
| C5 | An answer carries up to a dozen blocks | `assistant-answers.js:99-391` | Answer, one trust badge, sources, up to three follow-ups, an icon bar; technical details in one disclosure; after a refusal offer "Choose files" and "Search catalogs" **Done 2026-12-25** | M |
| C6 | The Library repeats its counts four times; the upload panel holds upload, import and the whole catalog search | `files.html:92-248` | Tabs with counts as the only status strip; "Add files" as a dialog with Upload, Import by ID, Search catalogs **Done 2026-12-25** (an empty library shows the same panel in the page) | M |
| C7 | The catalog select has 43 options; the webpage source is a hidden mode; years are free text | `files.html:173-235` | Group chips with Automatic first; single catalogs under "Choose catalogs"; "Import a webpage" with only a URL; numeric years with field-level errors **Done 2026-12-25;** the webpage form is called "Find links on a webpage", because that source lists links and imports nothing | M |
| C8 | Inconsistent names (Screen / Submit for screening / Running / In progress; leftover "Assistant", "Files", "Ops"; brand "B" on the guide) | listed in the UX review | One glossary: Check, Source check, passages, Answer depth | S  **Done (kept the established terms):** Ask, Library, Admin everywhere; "In progress"; "Screen"; guide brand and copy fixed. |
| C9 | Native `confirm`/`prompt` for destructive actions; Suspend without confirmation | `files-detail.js:359,371`, `files-bulk.js`, `ops-mode.js:28-45` | One styled dialog; Suspend states its effect and requires a reason **Done 2026-12-25:** `dialog.js`; the server also refuses a suspension without a reason | S–M |

Also: action results shown at the page top (off-screen on phones), a cramped phone layout in Ask, contrast below
4.5:1 on two phone-only colours, the invisible file-input tab stop, a 6-column empty row in a 7-column table, Admin
opening with an explainer instead of health, and audit rows showing workspace UUIDs. **Done 2026-12-25.**

### D. Product, evidence and thesis

| ID | Finding | Change | Effort |
|---|---|---|---|
| D1 | RQ1 is mostly unmeasured live; results sit at the ceiling | A0–A4 ×3, interleaved, on `grounding-v1` (200 cases, never completed paid) plus version-conflict and derived-value cases; report per-question flip rates and paired tests | M (≈ CHF 1–2) **Stopped by the owner after 14 of 36 runs, grounding set only:** no step measurably changed correctness; the hard set was run later for A3 and the router only ([results](evaluation-results-2026-12-26.md)). |
| D2 | RQ2 has no dev/test split; thresholds came from one 22-question run | A split field in the golden sets; fit the thresholds on dev from the logged `topScore`/verdicts, report on test | M **Done 2026-12-25 on the grounding set:** the scores of covered and uncovered questions overlap completely, so the thresholds stay at 0.5 / 0.01 ([calibration](corrective-rag-calibration.md)). |
| D3 | RQ3 samples are small; `name-holiday` flipped in 2 of 4 runs | P2 ×10 with per-pair flip rates and Wilson intervals; 20+ injection and smuggling cases | S–M (≈ CHF 0.10) **Done 2026-12-26:** 4 of 140 pair observations split, all on names; with 60 names, foreign ones were not refused more often than common Swiss ones, rare Swiss ones were; 0 of 160 attack answers obeyed ([results](evaluation-results-2026-12-26.md)). |
| D4 | RQ4 is partly unanswerable after dropping the local model | Re-scope with the advisor to "the router saves calls at equal quality", reported on FAST/DEEP questions | S **Reopened:** a local answer model was measured on 2026-12-25 with no measurable quality difference and about four times the latency ([results](evaluation-results-2026-12-25.md)). Draft for the advisor: [rq4-draft.md](rq4-draft.md). |
| D5 | Superseded versions are a measured, repeated failure | "Replaces document X" on upload; down-rank or exclude superseded versions; this is also an RQ1 lever | M **Built and measured 2026-12-26:** marked versions no longer give outdated answers, and questions about versions still search the old one (fixed in `d36eb89`) ([results](evaluation-results-2026-12-26.md)). |
| D6 | Live browser suites last passed before the redesign; Compare, draft check, memo Studio, agent and media search have no live test | Run `browser-live`; one paid end-to-end journey; label each use case as unit, stubbed UI or live **Labels done 2026-12-25** ([use cases](use-cases.md)); `browser-live` and the other live suites passed 2026-12-25; the paid journey is open | S–M |
| D7 | Missing for daily use: passage search in the Library (the service exists for MCP), copy an answer with sources, a notification when indexing finishes, a sample workspace for onboarding | Add those four; sharing and versioning later **Done 2026-12-25:** "Search inside files" (`POST /api/search`), a message in the page and the tab title when screening or indexing ends, sample files for an empty library (into the current workspace, because a workspace cannot be deleted); copying with sources existed | S each |

### P. Performance and cost

| ID | Finding | Expected gain | Change | Effort |
|---|---|---|---|---|
| P1 | The corrective `merge` reranks lists that were already scored; up to 120 passages in one rerank | 1–5 s and 2–4 calls per question that searches again | Sort by existing scores; cap new candidates at about 20; skip when the first verdict is clearly incorrect | S–M  **Done:** the corrective merge sorts by the existing scores without another rerank; rewritten queries share about twice the workspace pool (60 instead of 120 passages for three rewrites). |
| P2 | Router off by default; arm D cut second searches by half and calls by 7 % with no measured loss | 5–7 % fewer calls | Turn on after three interleaved D/A3 runs (§D1) | S **Done 2026-12-25 (owner decision):** on in Compose; Ask has an Auto depth, used by default. On the hard set no question changed, but that set is at its ceiling ([results](evaluation-results-2026-12-26.md)). |
| P3 | `hnsw.ef_search` left at 40; off-topic recall 0.705 vs 1.00 at 200 | Recall as the table grows | `set local hnsw.ef_search = 200`; benchmark the production SQL at 100k+ chunks | S  **Done:** `hnsw.ef_search = 200` for every search. |
| P4 | One TTL (300 s) for embeddings and answers; a cache hit still pays a rerank | Repeated questions with 0 provider calls | Embedding TTL in days; answer TTL 1 h; a rerank-result cache | S–M  **Done:** embeddings 7 days, answers 1 h. No rerank cache: the median rerank takes 0.19 s, and evidence grading still calls the model. |
| P5 | Screening shares a 512-token output limit with a schema needing about 2k; invalid JSON retried with the full 100k-character window | Fewer full-cost retries | Per-role token limits; log `finish_reason=length` | S  **Done:** screening gets at least 2048 output tokens; structured answers cut off at the limit are logged. |
| P6 | The full context goes to both the answer and the grounding call (≈ 7–8k tokens each) | Up to half the input tokens of the check | Send the verifier only the cited passages; drop the statistics block unless asked | M  **Done 2026-12-26, on in Compose** (`RAG_GENERATION_GROUNDING_CITED_FIRST`): cited passages first, all passages before a rejection; 20 % lower cost per run, no measurable loss ([results](evaluation-results-2026-12-26.md)). The statistics block stays: dropping it would change the answer prompt. |
| P7 | Follow-up suggestions add a planner call after every streamed answer | 15–18 % of chat calls in the UI | Generate on request or cache with the answer | S  **Done:** generated on request ("Suggest questions"), no longer after every answer. |
| P8 | Diagnostics and usage writes on the hot path; Redis without a circuit breaker | Tail latency | Write after the response; a breaker around Redis | S–M  **Done:** breaker (3 failures, 30 s pause; deletes always tried). Diagnostics writes stay synchronous: measured below 1 ms. |
| P9 | Per-operation timeouts missing (60 s × 3 for every call); indexing shares the 20 permits with queries | Bounded p99, fewer 503s | Embed/rerank 10 s, structured 20–30 s, answer 60 s; one retry for interactive calls; a separate indexing pool | S–M  **Done:** embed/rerank 10 s, structured 30 s, answers and screening 60 s; one retry. No separate indexing pool: indexing has 2 workers, so it holds at most 2 of the 20 permits. |
| P10 | The reranker and embedding models in use have no price rows, so known cost is too low | Correct cost reporting | Add price rows for `bge-reranker-v2-m3` and `Qwen3-Embedding-8B` | S  **Done:** the Qwen3 embedding model has a price row (V55); the reranker was already priced. |

### T. Tests and CI

| ID | Finding | Change | Effort |
|---|---|---|---|
| T1 | The browser lane runs one class at a time and sets the CI wall clock | Surefire `forkCount=2` in the `frontend` profile; `page.clock()` instead of fixed waits | S–M  **Done:** two test JVMs; the browser lane takes 105 s instead of 193 s locally, 2 min 55 s instead of 4 min 40 s in CI, with the same merged JavaScript coverage. |
| T2 | Eight focus assertions read the focus once, as the test that flaked did | `assertThat(locator).isFocused()` | S  **Done:** nine assertions use retrying `isFocused()`. |
| T3 | Tests sleep or assert wall-clock durations; some prove "nothing happened" by waiting 300 ms | Latches and an injected `Clock`; wait for a positive signal | S  **Done:** tests of slow services block on a latch instead of sleeping and no longer measure time; the Library polling tests use the browser's test clock or wait for the polls themselves. Kept: two tests of a minimum gap between requests, the fetcher's real timeouts, and short settling waits in the accessibility tests. |
| T4 | 0.4 points of branch headroom; five modules without a gate; no aggregate report | Per-module floors at current minus one point; `report-aggregate`; print every module in CI | S  **Done:** the coverage check runs in every module with its own floor; CI prints a table of all modules. `report-aggregate` was not added. |
| T5 | Gaps: MCP 401/429/503, the live-gate consent refusal, `AnswerEventStream`, `SharedCacheTier`, `CatalogConfiguration`, missed branches in `RateLimitFilter`, `DoclingDocumentParser` | Targeted tests, starting with the paths A1 and A3 change | M  **Done:** tests for every listed gap; the live gate is tested in a copy with a stub runner, so the test can never start a paid suite. |
| T6 | Ten hand-built fake HTTP servers; the storage JSON repeated 21 times in browser tests | One `StubServer` in `testsupport`; `routeJson` and `storageJson` helpers | M  **Done:** `testsupport.StubServer` replaces six hand-built servers; `routeJson` replaces 62 browser stubs and `storageJson` the repeated storage answer. Two servers stay separate: the fault-replay server and the one in the security module. |

### E. Maintainability (refactor when touching the code)

| ID | Finding | Change | Effort |
|---|---|---|---|
| E1 | 192 web exceptions thrown outside the API layer; status depends on where an exception came from | A small domain exception set mapped once; an ArchUnit rule against `org.springframework.web` outside `api` | L |
| E2 | Telescoping constructors kept for tests (GroundedGenerator 9, IndexingJobService 5, IndexingJobWorker 4) and a worker branch that exists only for them | One constructor per bean; defaults in `testsupport` | M |
| E3 | `ExecutionMetadata` with six extra constructors and positional nulls; `IndexingJob` with 27 fields | `empty()` and a builder | S–M |
| E4 | `GroundedGenerator` does six jobs; `IndexingJobWorker.runClaimed` is 110 lines; `IndexingJobStore` creates its own transaction manager per call and holds a lock across an S3 call | Split prompt, grounding loop and diagnostics; stage steps; inject `TransactionOperations` | M |
| E5 | Configuration in three styles with disagreeing defaults (embedding dimension in four places, upload limits in five, a dead `app.enrichment` block) | Validated `@ConfigurationProperties` per prefix, defaults only in the YAML | M |
| E6 | Catalog connectors and open-text importers implement the same sources twice and have drifted | One adapter per source with search and fetch; a base connector | M |
| E7 | Frontend: page scripts coupled through globals; functions up to 314 lines; six raw `fetch` calls beside the shared client; a generated dark theme instead of colour variables | ES modules (no bundler, CSP-compatible); colour variables so dark mode is a few KB; `RagApi` everywhere | L |
| E8 | Dead code: `LlamaCppReranker`, `MlxWhisperSpeechTranscription`, `NoopImprovementStore` in main, unused CSS (`rag-flow.css`, about 6 KB in `assistant.css`), the mockups in the production image | Delete or move to tests | S |

### F. Freeze list

No new work on: further catalogs (consider moving the niche ones behind `rag.catalog.extended`), Compare, memo
Studio, BibTeX, dark-theme extensions, panel resizing, the self-improvement endpoints without UI. They map to no
research question and add surface to maintain.

## Roadmap

| Phase | Scope | Size |
|---|---|---|
| 0 | A1–A9, T2, the UX quick fixes C1, C2, C8 | ~2 days |
| 1 | B1, B2, B3, B7; P1, P3, P5, P10; T1, T4 | ~1 week |
| 2 | D1–D4 (paid, ≈ CHF 2), then decide P2; D5 | 1–2 weeks |
| 3 | C3–C7, C9; D6, D7 | 1–2 weeks |
| 4 | B4–B6, B8; P4, P6–P9; T3, T5, T6 | as capacity allows |
| ongoing | E1–E8 only where a change touches the code | – |

## The next two hours

Phase 0's verified defects, in this order, each with a failing test first:

1. A1 MCP `catalog_search` checks (25 min)
2. A2 best-effort diagnostics in `GroundedGenerator` (20 min)
3. A3 rate limiter: bounded, fail open, `/api` only (30 min)
4. A4 service worker update and versioned assets (25 min)
5. A6 Library link for every member, A5 polling backoff and stream cancel (20 min)

Then CI, a deploy to `dev_test_2` and the usual checks. The rest of Phase 0 (A7–A9, T2, C1, C2, C8) fits in the
following session.
