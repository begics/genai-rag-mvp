<!-- Audit run on 2026-12-18 before the additive changes in docs/optimization-report.md were applied. -->
# API audit (read-only), RAG service

Scope: the `/api/` calls found in `frontend-service/public/*.js` and `frontend-next-service/public/*.js`, plus the controllers behind them. Paths are relative to `rag-services/rag-service/src/main/java/com/begics/rag/` (call it `R/`) unless stated. Nothing was run; every item below is read from code. Items marked "unverified" are inferences.

## How errors work today (needed to read the tables)

- MVC errors: `R/api/ApiExceptionHandler.java:17-29` returns a `ProblemDetail` (`application/problem+json`) with `status`, `detail` (= message), `code`, `errorId`, optional `traceId`, plus an `X-Error-ID` header. There is no `message` key in this body.
- Message text: `ApiFailures.java:27-44` uses the generic text per status. It uses the exception's own reason only for `ResponseStatusException` with status below 500 or `CapacityExceededException`.
- Streams: `AnswerEventStream.java:45` sends `event: error` with `{status, code, message, errorId, traceId}`. That uses `message`, not `detail`.
- 429: `shared-spring-common/.../RateLimitFilter.java:62-69` writes `{status, code, detail}` and a `Retry-After` header. It has no `errorId`. The filter only runs in security-service (the gateway).
- 401 and security-level 403: `SecurityConfiguration.java:71-73` uses `HttpStatusEntryPoint`, so the body is empty. There is no `AccessDeniedHandler` anywhere in the main code (grep found none), so those bodies are not `ProblemDetail`.
- What the clients read:
  - `frontend*/public/api-client.js:16-21` reads `payload.detail || payload.message || payload.error`, then appends `errorId`.
  - SSE: `assistant-answers.js:31-36` reads `value.message` and `value.errorId`.
  - Ops pages: `ops.js:12-19` and `ops-incidents.js:38-41` ignore the body entirely.
- Authorization: `rag/security/SecurityConfiguration.java:54-70` lists the endpoints open to any authenticated user, and `/api/**` otherwise needs `ROLE_FULL_ACCESS`. `AccessAuthorityMapper.java:11-18` grants FULL_ACCESS only to an admin with a local login. The same allow-list is copied in `security-service/.../SecurityConfiguration.java:152-185`.
- Workspace: every workspace endpoint calls `WorkspaceAccessService.resolve` (`shared-spring-common/.../WorkspaceAccessService.java:25-45`).
  - A malformed id gives 400 "Invalid workspace ID".
  - A workspace the caller does not own gives 403 "Workspace access denied".
  - A missing header resolves to the caller's personal workspace.
  - Only the OWNER role exists.

## 1. Endpoint table

Columns:
- Auth: "auth" means any authenticated user; "FA" means FULL_ACCESS only (admin with local login).
- WS: the endpoint is scoped by `X-Workspace-ID`.
- Tests: "Ctl" is a controller or MockMvc test; "Svc" is a service or store test; "Sec" is a security-config test; "Stub" is only the frontend smoke tests against a stub backend, which prove nothing about the real server.

| Method and path | Controller | Auth / WS | Errors it can return | Tests |
|---|---|---|---|---|
| GET `/api/me` | WorkspaceController:35 | auth / no | 401 | Ctl WorkspaceScopedControllersTest:185 |
| GET `/api/workspaces` | WorkspaceController:45 | auth / owner list | 401 | Ctl WSCT:194 |
| POST `/api/workspaces` | WorkspaceController:62 | auth / no | 400 (generic text), 401, 403 CSRF | Ctl WSCT:194 (happy path only) |
| GET `/api/documents` | WorkspaceController:50 | auth / WS | 400 bad ws, 403 | Ctl WSCT:209 |
| GET `/api/storage` | WorkspaceController:56 | auth / WS | 400, 403 | Ctl WSCT:209 |
| GET `/api/documents/{id}/content` | DocumentController:27 | auth / WS | 400 (chunk below 0, excerpt over 2000), 404, 403 | Ctl WSCT:156,169 |
| GET `/api/documents/{id}/statistics` | DocumentStatisticsController:23 | FA / WS | 404, 403 | Ctl DocumentStatisticsControllerTest:20,47 |
| GET `/api/limits` | LimitsController:15 | auth / no | 401 | Sec only; no controller test; Stub |
| GET `/api/pipeline-info` | PipelineInfoController:18 | auth / no | 401 | Sec only |
| GET `/api/csrf` | CsrfController:9 | auth / no | 401; 429 at 60/min | Sec, RateLimitFilterTest |
| POST `/api/uploads` | UploadController:34 | auth / WS | 400, 403, 409 (key reused with different content), 413, 429 | Ctl UploadControllerTest:26,50; Svc DocumentUploadServiceTest:359-435; 413: UploadMultipart*LimitTest |
| POST `/api/uploads/batch` | UploadController:47 | auth / WS | as above | same |
| DELETE `/api/uploads?key=` | UploadController:62 | auth / WS | 404 (key outside the workspace), 409 (active job), 403 | Sec; Svc (StorageQuotaService); no controller test |
| GET `/api/indexing-jobs` | IndexingController:52 | auth / WS | 403 | Stub only (no MockMvc test); store IT for `recent` |
| GET `/api/indexing-jobs/{id}` | IndexingController:58 | auth / WS | 404, 403 | Stub; Svc IndexingJobServiceLifecycleTest:47 |
| POST `/api/indexing-jobs` (text) | IndexingController:32 | FA / WS | 400, 409 (key), 413, 503 | Ctl IndexingControllerTest:44-58; no frontend calls it |
| POST `/api/indexing-jobs/s3` | IndexingController:42 | auth / WS | 400, 404 (key outside ws), 409 (key), 413, 503 | Svc IndexingJobServiceTest:83,98; no MockMvc test; Stub |
| POST `/api/indexing-jobs/{id}/approve` | IndexingController:64 | auth / WS | 404, 409 "not awaiting approval", 503 | Svc IndexingJobServiceLifecycleTest:47; no controller test |
| POST `/api/indexing-jobs/{id}/reject` | IndexingController:71 | auth / WS | 404, 409 | Svc IndexingJobServiceTest:286, Store IT:116; no controller test |
| POST `/api/indexing-jobs/{id}/cancel` | IndexingController:77 | FA / WS | 404, 409 (finished or SAVING); already cancelled returns 200 | Ctl IndexingControllerTest:32; Svc IndexingJobServiceTest:52,72 |
| POST `/api/documents/reindex-embeddings` | IndexingController:83 | FA / WS | 429 at 2/min | Ctl IndexingControllerTest:77; no frontend calls it |
| POST `/api/query` and `/api/query/stream` | RagController:36,46 | auth / WS | 400, 403, 429 (30/min), 502/503; stream: error event after first event | Ctl RagControllerTest:45-102 |
| POST `/api/agent/query` and `/stream` | AgentController:34,43 | auth / WS | as above | Ctl WSCT:312; stream: Stub and RateLimitFilterTest only |
| POST `/api/search` | PassageSearchController | auth / WS | 400, 403, 429 (30/min, daily question cap), 502/503 | Ctl PassageSearchControllerTest |
| GET `/api/query-diagnostics/{id}` | QueryDiagnosticsController:23 | auth / WS | 404 "not found or expired" | Ctl WSCT:95 |
| POST `/api/query-diagnostics/{id}/follow-ups` | QueryDiagnosticsController | auth / WS | 404 "not found or expired", 429 (30/min) | Ctl WorkspaceScopedControllersTest, QueryDiagnosticsServiceTest |
| POST `/api/feedback` | FeedbackController:29 | auth / WS | 400, 403 | Ctl WSCT:223 |
| GET `/api/feedback/summary` | FeedbackController:38 | auth / WS | 403 | Ctl WSCT:223 |
| GET `/api/budget`, GET and POST `/api/budget/requests` | UserBudgetController:26-40 | FA / no | POST: 400, 409 | Svc UserBudgetServiceTest; no controller test |
| GET `/api/admin/budgets/requests`, POST `.../{id}/approve` and `/reject` | UserBudgetController:42-57 | FA / no (no separate admin check) | 409 "missing or already decided" | Svc (concurrency test exists); Sec |
| GET `/api/ops/metrics`, `/signals` | OpsMetricsController:21, OpsIncidentController:32 | FA / WS | 400 (days outside 1-90), 403 | Ctl WSCT:106,126; signals: Stub only |
| GET and POST `/api/ops/incidents`, PUT `/{id}` | OpsIncidentController:39-59 | FA / WS | 400, 404 | Ctl WSCT:137 |
| GET `/api/ops/readiness` | OpsReadinessController:16 | FA / no | none | Ctl WSCT:113 |
| GET and POST `/api/ops/evaluations`, GET `/datasets`, `/{runId}` | OpsEvaluationController:33-70 | FA / WS | 400, 404, 503 queue full | OpsEvaluationControllerTest (calls methods directly, no HTTP) |
| GET and POST `/api/ops/ragas/jobs`, GET `/{jobId}` | OpsRagasController:29-48 | FA / WS | 400, 502/503 from the evaluator client | No controller test; service tests only |
| GET `/api/self-improvement/events`, `/prompts`, `/retrieval-config`, POST `/retrieval-config`, `/prompts`, `/prompts/register`, `/prompts/promote`, `/cycle`, `/knowledge-gaps`, `/retrieval-recommendations` | SelfImprovementController | FA / WS | 400, **500 on business refusals (see F5)** | Ctl WSCT:237-312 |
| `/api/admin/provider-usage` (not called by the frontends) | ProviderUsageController:22 | FA / no | 400 | Sec only |

Not in the frontend list but on the same controllers: `/api/page-access` (WorkspaceController:41, 204) and the quality-evaluation internal endpoints (out of scope).

## 2. Findings (ordered by severity, then id)

Class: SAFE means additive, testable, and old clients keep working. DECISION means breaking or needs the owner.

| Id | Endpoint(s) | What is wrong | Evidence | Sev | Class |
|---|---|---|---|---|---|
| F1 | POST approve, reject, `/s3` (bulk loops) | The gateway limits approve and reject to 10 per minute per route per client address, and `/s3` to 10 per minute. The Files bulk approve loop and the bulk retry loop send one request per file with no pause. File 11 in a minute gets 429 and is listed as "failed". Neither client reads `Retry-After` (grep finds none in either frontend). The 429 body has no `errorId`. | RateLimitFilter:97-102,113-120 (limits), :56 (key is `getRemoteAddr`); files-bulk.js:118,187; 429 is excluded from key rotation in assistant-files.js:275 | high | SAFE (client honours `Retry-After` and retries once; server adds `retryAfterSeconds` to the 429 body). Raising the limits is a DECISION. |
| F2 | POST approve, reject | A repeated approve or reject (double click, retry after a lost response) returns 409 "not awaiting approval" even when the earlier call succeeded, and the body does not say what state the job is in. Cancel is already idempotent (returns 200 if CANCELLED), so the three actions are inconsistent. The race itself is safe: the store uses a conditional `UPDATE ... WHERE status='AWAITING_APPROVAL'`. | IndexingJobService:154-156,168-169 vs :190; IndexingJobStore:359-376 | medium | SAFE for the extra field on the 409. Changing 409 to 200 on a repeat is a DECISION. |
| F3 | POST `/s3` used as "Try again" | Retry sends a fresh `crypto.randomUUID()` key every click. Two clicks, or a lost response, create two jobs for the same object. Without the same key the server does not de-duplicate (a job is created whenever the key is absent or new). | files-detail.js:280, files-bulk.js:121 (classic; next: files-detail.js:283); IndexingJobService:117-129 | medium | SAFE (client uses a key derived from the failed job id, for example `retry:<jobId>`) |
| F4 | all `@Valid` endpoints, missing params | Every validation failure returns the same text "The request is invalid. Check the required fields and input limits." The failed field is not named. Examples: workspace name blank or over 120, feedback comment over 2000, missing `key` or `chunk` parameter. The client shows exactly that text. | ApiFailures:28,41-44 (only `ResponseStatusException` reasons pass through); ApiModels:12-13,101-114,145; assistant.js:242 | medium | SAFE (add `errors:[{field,message}]` in an override of `handleMethodArgumentNotValid` and `handleHandlerMethodValidationException`; leave `detail` unchanged) |
| F5 | POST `/self-improvement/prompts/promote` and `/prompts/register` | A business refusal ("need at least 3 classified feedback samples", "Workspace already has an active prompt") throws `IllegalStateException`. That falls into the catch-all and returns 500 INTERNAL_ERROR with "report the error reference", and the useful text is withheld. | PromptVersionService:30,60; ApiExceptionHandler:31-34; ApiFailures:36-38 | medium | SAFE (map to 409 with the reason; no client reads the status except 401) |
| F6 | 401, 403 from the security layer, CSRF 403 | These responses have an empty body and no `errorId`. The `ApiFailures` 403 message ("Check the selected workspace") is only reachable for workspace 403s. The client falls back to "Request failed (403)". The `/error` dispatch body is unverified. | SecurityConfiguration(rag):71-73; no `AccessDeniedHandler` anywhere; api-client.js:18 | medium | DONE (shared `ApiProblemResponses`, see docs/optimization-report.md) |
| F7 | Ops pages (both clients) | `getJson` and `json` discard the body, so the server's reasons never show ("Period must be between 1 and 90 days", "Incident not found", the paid-run refusal). Users see "Request failed (400)". Server already sends `detail`. | ops.js:12-19 (next: ops.js:21), ops-incidents.js:38-41 | medium | SAFE (client: route through `RagApi.responseJson`) |
| F8 | statistics, cancel, `/api/budget*`, text enqueue, reindex | These need FULL_ACCESS (admin with local login), but sibling Files endpoints (list, content, approve, reject, delete) only need authentication. The Files page calls statistics (files-detail.js:76), cancel (files-bulk.js:53) and budget (files-budget.js:18). A user who is authenticated but not FA gets a bodyless 403 on those (F6). Budget admin endpoints have no explicit admin check; they rely on FA implying admin. The allow-list is copied in two services, so it can drift. | SecurityConfiguration(rag):59-69; security-service SecurityConfiguration:152-185; AccessAuthorityMapper:11-18; UserBudgetController:42-57 | medium | DECISION (owner chooses whether non-FA users may use statistics and cancel; extract one shared allow-list is SAFE) |
| F9 | cancel, DELETE `/api/uploads`, POST `/workspaces`, `/feedback`, `/ops/ragas/jobs`, `/ops/evaluations`, `/self-improvement/cycle` | No per-route limit, only the global 300 per minute per client. `ragas` and `evaluations` start paid work; `evaluations` has a `paidRunConfirmed` flag, `ragas` has none. The rate-limit key is the remote address, so users behind one proxy share a budget (unverified whether forwarded headers are applied). | RateLimitFilter:18,97-127 | medium | DECISION (limits are policy) |
| F10 | POST `/workspaces`, `/ops/incidents`, `/feedback`, `/self-improvement/cycle` | No `Idempotency-Key`, so a retry after a lost response creates a duplicate workspace or incident (names are not unique). Only uploads, `/s3` and text enqueue honour the key. | WorkspaceController:62-67 (`workspaces.create` always inserts, WorkspaceAccessService:70-72); assistant.js:242 | medium | SAFE (accept an optional header on workspaces and incidents with a small keyed table; needs a migration) |
| F11 | `/api/documents`, `/api/storage`, `/api/indexing-jobs` | The clients recompute or hard-code what the server knows. (a) Join three lists by `source` or `key` (files-library.js:60-90). (b) Hard-coded 50 MiB index limit (files-library.js:96, assistant.js:45) that "no API field exposes" (optimization-report). (c) Hard-coded "/4" retry ceiling in two files (files-library.js:108, assistant-pipeline.js:99) while the server has it in SQL (IndexingJobStore:231-236). (d) Extension-based classification (files-library.js:12-24). (e) Change detection by `JSON.stringify` of all three lists (files.js:258) because there is no ETag. | cited | medium | SAFE (add `indexFileBytes` and `maxAttempts` to `/api/limits`; add `ETag` / `If-None-Match` to the three list GETs) |
| F12 | `/api/storage`, `/api/documents`, `/api/indexing-jobs` | One Files load sends the storage list, the job list and the document list. Each storage file repeats `status`, `stage`, `chunks`, `indexed`, `errorMessage` that also come from jobs and documents. `jobType` in `IndexingJobResponse` is read by no client. About 0.43 KB per file (docs/frontend-baseline.md). Pagination was decided against, so only byte-level fixes apply. | ApiModels:16-20,123-129; grep for `.jobType` in both `public/` dirs is empty | low | SAFE (ETag/304 from F11; compression is a gateway setting, not verified here) |
| F13 | GET `/self-improvement/knowledge-gaps`, `/events` | `limit` is passed to SQL `limit ?` unclamped. A negative value reaches the database and becomes a 500; a huge value returns everything. `retrieval-recommendations` clamps to 1-100 (SelfImprovementService:109), so the three are inconsistent. | SelfImprovementController:45,112; JdbcImprovementStore:99-105,304-309 | low | SAFE (clamp to 1-100, or 400 below 1) |
| F14 | SSE vs JSON errors | Two shapes: stream errors carry `message`, JSON errors carry `detail` and no `message`. 429 has a third shape. Clients tolerate it only by reading both keys. | ApiExceptionHandler:20-23; AnswerEventStream:45; RateLimitFilter:68 | low | SAFE (also set the `message` property on `ProblemDetail`; add `errorId` and `message` to the 429 body) |
| F15 | 503 queue full (enqueue, approve) | `CapacityExceededException` says "retry shortly" but no `Retry-After` header is sent, unlike the 429. | IndexingJobService:268-272; ApiExceptionHandler:24-28 | low | SAFE (header) |
| F16 | POST approve (queue full) | If the executor rejects, `failQueued` sets the job to FAILED after the approval is already recorded, and the caller gets 503. The 1-second dispatcher (`retryQueuedJobs`) would re-queue a QUEUED job anyway, so the failure is optional. Touching it changes recovery semantics. | IndexingJobService:229-234,259-273 | low | DECISION |
| F17 | DELETE `/api/uploads` vs POST `/s3` | Delete takes the per-user advisory lock and checks for active jobs; `enqueueS3` takes no lock, so a job can be created for an object that is deleted a moment later. It fails later on a missing object (benign, visible). | StorageQuotaService:111-121; IndexingJobService:112-134 | low | SAFE (take the same lock inside `jobs.create` for S3 jobs; needs an IT) |
| F18 | naming and status codes | Approve is 202, reject and cancel are 200. `/documents/reindex-embeddings` returns an `IndexingJobResponse`. `/prompts/register` vs `POST /prompts`. `/api/budget` vs `/api/admin/budgets`. `uploads?key=` for delete. 415, 405 and 406 errors map to the generic code `REQUEST_FAILED`. | IndexingController:65,72,78,83; SelfImprovementController:84,92; ApiFailures:16-26 | low | DECISION (renames break clients); a `code` for 405/415 is SAFE |
| F19 | POST `/ops/evaluations`, `/ops/ragas/jobs`, `/budget/requests` | `@RequestBody` without `@Valid`, so validation lives only in the services. A null body gives the generic 400. | OpsEvaluationController:62, OpsRagasController:46, UserBudgetController:38 | low | SAFE |

Test coverage gaps (also the evidence for the next section):
- `IndexingControllerTest.java:32-80` covers cancel, text validation and reindex only. There is no MockMvc test for list, get, `/s3` with the `Idempotency-Key` header, approve or reject. It also uses a stub advice (`ValidationAdvice`), not the real `ApiExceptionHandler`.
- No test fires two concurrent approves or an approve against a reject on the real store. `IndexingJobStoreQueriesIT.java:116` covers reject only; a budget approve-versus-reject concurrency test exists (a store test calling `budgets.decide`, lines 54-62, file not confirmed), the job approve has none.
- `OpsRagasController` and `LimitsController` have no direct test. `UserBudgetController` and `ProviderUsageController` are touched only by security tests.
- `OpsEvaluationControllerTest` calls controller methods directly, so statuses and bodies are not tested over HTTP.
- `ApiExceptionHandlerTest.java:24` uses a fake controller; nothing checks the 401 or 403 body through the real security chain (F6).
- The frontend smoke and journey tests run against a stub, so error-body shapes for 409, 413 and 429 are never checked against the real handler.

## 3. Top 10 SAFE items to do first

JaCoCo: each item adds tests alongside code, which only raises coverage. Keep new branches small and covered.

1. **F1: stop bulk loops failing at the rate limit.**
   - Client change: in `files-bulk.js` (approve at :187, retry at :118, both clients), when a response is 429, read `Retry-After`, sleep that many seconds (cap 60), and retry that file once. In `api-client.js` set `error.retryAfter` from the header.
   - Server change: add `"retryAfterSeconds":N` to the JSON written at `RateLimitFilter:68`.
   - Tests: extend `RateLimitFilterTest` (new field); add a browser journey with 12 files.
2. **F3: stable retry key.** In `files-detail.js:280` and `files-bulk.js:121` (both clients) replace `crypto.randomUUID()` with `"retry:" + job.id`. A repeat then replays the same job (`IndexingJobService:120-123`). Add a browser test with a double click.
3. **F2: tell the caller what state a 409 means.** In `IndexingJobService.approve` and `.reject` (lines 154 and 168), throw a `ResponseStatusException` subclass carrying `currentStatus` and `reviewedBy`, and have `ApiExceptionHandler` copy extra properties onto the `ProblemDetail`. Status and message stay the same. Test: MockMvc with the real handler, and a concurrent double approve against the store (new IT).
4. **F4: field-level validation errors.** In `ApiExceptionHandler` override `handleMethodArgumentNotValid` and `handleHandlerMethodValidationException` to add `errors:[{field,message}]` (field names only, never the rejected value). Leave `detail` unchanged. Test: blank workspace name, oversized feedback comment.
5. **F5: business refusals as 409.** In `PromptVersionService` throw `ResponseStatusException(CONFLICT, ...)` at lines 30 and 60, or catch in `SelfImprovementController`. Test: promote with fewer than 3 samples returns 409 with the reason.
6. **F6: structured 401 and 403 from the security layer.** Add an `AuthenticationEntryPoint` and an `AccessDeniedHandler` that write the same `ProblemDetail` (code `AUTHENTICATION_REQUIRED` and `ACCESS_DENIED`, `errorId`, `Cache-Control: no-store`) in both `SecurityConfiguration` classes; keep the status codes. Test: MockMvc with a real chain, anonymous and non-FA.
7. **F7: ops pages show server reasons.** Replace `getJson` (ops.js:12) and `json` (ops-incidents.js:38) with `RagApi.request` and `RagApi.responseJson`, or just parse `detail` on failure. Keep `error.status` for the 401 branch. Extend `FrontendOpsSmokeTest` with a 400 body.
8. **F11: expose what the clients hard-code.** Add `indexFileBytes` and `maxAttempts` to `DocumentLimits` (JSON gains two fields; old clients ignore them). Clients use them when present and fall back to 50 MiB and 4. Test: `LimitsController` MockMvc test (this endpoint has none).
9. **F14 and F15: one error shape and a retry hint.** Set a `message` property on the `ProblemDetail` in `ApiExceptionHandler:20`, add `errorId` and `message` to the 429 JSON, and send `Retry-After: 5` on 503 from `CapacityExceededException`. Test in `ApiExceptionHandlerTest`.
10. **Test gaps on the approval path (no production change).**
    - Add a MockMvc test of `IndexingController` with the real `ApiExceptionHandler`: approve and reject 404 and 409 bodies, `/s3` passing `Idempotency-Key` through, list and get.
    - Add `OpsRagasController` and `UserBudgetController` MockMvc tests (409 and 400 mapping).
    - Add an IT for a concurrent approve and reject on the same job: exactly one wins and the loser gets 409.

Next after these: F13 (clamp `limit`), F10 (idempotency for workspaces and incidents, needs a migration), F11's ETag work, F17.

## 4. Constraint check

- Approval gates and recovery: no item above changes who can approve or what a state transition does. F16 would, so it is marked DECISION.
- Old clients: every SAFE item adds a field, a header or a test; items 5 and 6 change the body or status of responses that no client branches on, and the one status change (500 to 409 in item 5) has no reader.
- Server-side pagination: not proposed. Payload items use ETag only.
