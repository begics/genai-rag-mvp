# GenAI RAG MVP Handoff

This document records the last known state, not a live health check. See
[README.md](README.md) for setup, [architecture](docs/architecture.md) for
the current source, and [operations](docs/operations.md) for release and
recovery procedures.

## Application and access

Document Knowledge Search is the authenticated landing experience. Every signed-in
user (GitHub-brokered or local) can use Ask, the Library and their own workspace-scoped
APIs. The Admin page, administrative APIs, paper import and catalog search are
restricted to full-access accounts (local Keycloak administrators). Nginx fails closed when page authentication is unavailable. `security-service`
owns Keycloak OIDC callbacks, browser sessions, CSRF, logout and coarse route
authorization and relays access tokens; `rag-service` independently validates
tokens and enforces API roles and workspace access.
The former public demo, walkthroughs and the earlier document-comparison feature are
removed from the source; today's Compare (one grounded question per document, side by side) was added later. The redesigned frontend (formerly `frontend-next`) is the only frontend since 2026-12-19; the classic one was retired.

GitHub sign-in and brokered bearer-token API requests are admitted only while the user is an active member of the
GitHub organization `begic-ai` (`RAG_GITHUB_ORG`; the check is on unless `RAG_GITHUB_ORG_CHECK_ENABLED=false`).
`security-service` asks GitHub through the Keycloak broker at sign-in, and re-checks browser sessions and bearer
tokens at most every 15 minutes (`GithubOrganizationAdmission`, `GithubOrganizationRecheckFilter`,
`GithubOrganizationBearerFilter`); a lookup failure denies access. The behaviour is covered by unit and integration
tests against stubs and described in the [README](README.md#sign-in-with-github) and the
[security-service README](rag-services/security-service/README.md). It has not been verified against the real GitHub
organization in any environment recorded here: the owner decided on 2026-12-25 not to test it. Do not rely on it as
the only access boundary for actions that incur provider charges.

## Last recorded deployments

- Both got `ee7354d` on 2026-12-26 after CI passed, each with a backup and a restore drill: ClamAV's scanner is the
  container's main process, so it restarts when it dies, and a signature reload peaks at about 1.2 GB of its 2 GB. A new
  container can briefly reach 1.9 GB, while the first signature update is tested as the scanner starts. On dev_test_2
  only the ClamAV container was updated (nothing else that runs had changed), so it still reports `5e99564`. All checks
  passed. `5e99564` is kept on the VM for rollback.
- Before that, the VM was updated in place to `5e99564` on 2026-12-26 with the images CI tested; the backup before it passed a restore
  drill, and all checks and the watch script passed. `d36eb89` is kept for rollback, but RustFS is now 1.1.0 and reading
  its data with 1.0.7 is untested, so a rollback should also restore the backup `20261226T161710Z-before-5e99564`.
- Before that, dev_test_2 was updated in place to `5e99564` on 2026-12-26 after CI passed, with a backup, a restore drill and the
  usual checks: the dark theme contrast fix and 12 dependency updates, among them RustFS 1.1.0. One full round of the 200
  grounding questions: 181 correct, inside the earlier range
  ([results](docs/evaluation-results-2026-12-26.md)).
- Before that, dev_test_2 only was updated in place to `1043115` on 2026-12-26 after CI passed, with a backup, a restore drill and the
  usual checks: a gender is no longer inferred from a name, plus the newer handling of questions about historical
  policies. **Partly measured:** one round with 60 names had no refusals, no "he" or "she", and none of 12 questions
  about another company got the first company's value ([results](docs/evaluation-results-2026-12-26.md)). The 200
  grounding questions were stopped after 42 on this release.
- Before that, dev_test_2 only was updated in place to `4673e6f` on 2026-12-26, without
  a new backup and without the usual checks: a rule for everyone is applied to a person the documents do not name, with
  its condition. **Partly measured:** one round of the 200 grounding questions showed no clear harm (183 correct,
  [results](docs/evaluation-results-2026-12-26.md)); one round with 60 names had no refusals (18 of 120 for
  rare Swiss names before). Parallel rounds exceed the
  provider's rate limit. Unit and integration tests passed locally. The change was
  merged to `main` before any measurement at the owner's request, so the next release from `main` includes it. The VM stays on
  `d36eb89`.
- Both were updated in place to `d36eb89` on 2026-12-26 after CI passed: questions about versions also search documents
  marked as replaced ([results](docs/evaluation-results-2026-12-26.md)). No migration (Flyway stays at 57). Both were
  backed up first; the dev_test_2 backup passed `restore-drill.sh`, the VM's was not fetched or drilled. The VM runs the
  published images as `integration-20261226-d36eb89`, with `integration-20261226-4ba61a3` kept for rollback (not tried).
  The checks listed for `4ba61a3` passed on both. The version questions were asked with the real model on dev_test_2
  only; on the VM no question was asked.
- Both were updated in place to `4ba61a3` on 2026-12-26 after CI passed: a storage account per service, releases that
  run the images CI tested, and cited passages checked first (on in Compose,
  [results](docs/evaluation-results-2026-12-26.md)). No migration (Flyway stays at 57). Both were backed up first; the
  dev_test_2 backup passed `restore-drill.sh`, the VM's was not fetched or drilled. dev_test_2 builds its images
  locally; the VM runs the published images by digest as `integration-20261226-4ba61a3`, with
  `integration-20261225-bafa254` kept for rollback (not tried). On both: the checks listed for `bafa254` passed again,
  and rag-service and extractor-service have no S3 key variables, only their own account files. On dev_test_2,
  `rag-live`, `extraction-live`, `browser-live` and `test-storage-accounts.sh` passed after the deployment. On the VM no
  file was uploaded and no question asked.
- Both were updated in place to `bafa254` on 2026-12-25 after CI passed: phase 4 of
  [optimization plan round 3](docs/optimization-plan-3.md) (rag-service connects as the restricted `rag_app` account;
  separate networks, with Docling and Redis read-only and on internal ones; log rotation; the audit head in backups;
  `scripts/ops/watch.sh`; per-call time limits, one retry, answers cached for an hour and embeddings for seven days; a
  Redis breaker; follow-up questions only on request). No migration (Flyway stays at 57). Both were backed up first
  (`before-bafa254`); the dev_test_2 backup passed `restore-drill.sh`, the VM's was not fetched or drilled. The VM runs
  `integration-20261225-bafa254` with `integration-20261225-598a4bd` kept for rollback. On both: initializers exit 0,
  structured 401 on the three APIs, only `rag_app` connected to the database and without rights to change audit events
  or create tables, the frontend cannot reach PostgreSQL, Docling cannot reach the internet, no rag-service error logs.
  No question was asked signed in, "Suggest questions" was not tried, and no paid suite was run. Commit pins for the CI
  actions (B8) were reverted because the repository's allowed-actions list refuses them.
- Both were updated in place to `598a4bd` on 2026-12-25 after CI passed: phase 3 of
  [optimization plan round 3](docs/optimization-plan-3.md) (automatic screening, one "Add files" dialog, catalog
  groups, `POST /api/search`, sample files, shorter answers, Admin opening with readiness). No migration (Flyway stays
  at 57). Both were backed up first (`before-598a4bd`); the dev_test_2 backup passed `restore-drill.sh`, the VM's was
  not fetched or drilled. The VM runs `integration-20261225-598a4bd` with `integration-20261225-f8bf910` kept for
  rollback. On both: initializers exit 0, structured 401 on the three APIs, the new Library assets served, no rag-service
  error logs. The search was not tried signed in, and the paid live suites of D6 were not run.
- Both were updated in place to `f8bf910` on 2026-12-25 after CI passed: the difficulty router is on
  (`RAG_ROUTER_ENABLED`, default true in Compose) and the Ask page has an Auto depth, used by default. Both were backed
  up first (`before-f8bf910`); the dev_test_2 backup passed `restore-drill.sh`, the VM's was not fetched or drilled.
  The first dev_test_2 attempt stopped because Keycloak was briefly unhealthy during the image build; the second
  succeeded. The VM runs `integration-20261225-f8bf910` with `integration-20261225-191a285` kept for rollback. On both:
  initializers exit 0, structured 401 on the three APIs, no error logs. Routing was not tried with a signed-in question.
- Both were updated in place to `191a285` on 2026-12-25 after CI passed: phase 2 of
  [optimization plan round 3](docs/optimization-plan-3.md) as far as it is built (documents marked as replaced leave
  search and planning, V57; the Library's Versions section; `firstTopScore` in the retrieval check) and an optional
  answer model on the host ([local models](docs/local-rag-models.md)), off by default. dev_test_2 was backed up to
  Flyway 56 state first and that backup passed `restore-drill.sh`; the VM release took its own backup, which was not
  fetched or drilled. The VM runs `integration-20261225-191a285` with `integration-20261225-5238403` kept for
  rollback. On both: initializers exit 0, structured 401 on the three APIs, Flyway 57, no error logs. During the
  dev_test_2 build Docker ran out of memory and killed clamd; the container was restarted and is healthy.
- Both were updated in place to `5238403` on 2026-12-25 after CI passed: phase 1 of
  [optimization plan round 3](docs/optimization-plan-3.md) (Qwen3 embedding price row; `hnsw.ef_search` 200; 2048
  output tokens for screening; the corrective merge without a third rerank; Keycloak brute-force detection and events;
  backups before every VM release with a restore drill; limits per signed-in account, 200 questions a day without full
  access, an optional spend guard; virtual threads and a connection ceiling in the gateway; two browser test JVMs and
  coverage floors in every module). Migrations V55 and V56. dev_test_2 was backed up first with
  `scripts/ops/backup.sh` (workstation, `~/.local/share/genai-rag-mvp-backups/dev-test-2`); the VM release took its
  own backup (`~/backups/genai-rag-mvp/20261225T092314Z-before-5238403`), which was fetched to the workstation and
  passed `restore-drill.sh`. The VM runs `integration-20261225-5238403` with `integration-20261224-121af7d` kept for
  rollback. On both: initializers exit 0, structured 401 on the three APIs, Flyway 56, the assets served, no error
  logs. `KEYCLOAK_REALM_ADMIN_PASSWORD` is not set on either. No paid suite was run.
  Later that day the owner set the monthly spend limit to CHF 5; it is on for the VM (`compose.integration_test.yaml`)
  and still off on dev_test_2, where the running ablation would reach it.
- Both were updated in place to `121af7d` on 2026-12-24 after CI passed: the rest of phase 0 of
  [optimization plan round 3](docs/optimization-plan-3.md) (cache hits keep answer metadata and the retry mode is part
  of the cache key; a document deleted mid-query is left out instead of failing it; approval comes after the screening
  findings; Try again with the Retry-After countdown when the model provider is busy; consistent page and action
  names; retrying focus assertions). No migration (Flyway V54), so no backup was taken. The VM runs
  `integration-20261224-121af7d` with `integration-20261224-2f67c00` kept for rollback. On both: initializers exit 0,
  structured 401 on the three APIs, the new assets served, no error logs. No paid suite was run.
- Both were updated in place to `2f67c00` on 2026-12-24 after CI passed: items A1–A6 of
  [optimization plan round 3](docs/optimization-plan-3.md) (MCP `catalog_search` follows the web access and read-only
  rules; a failed diagnostics write no longer fails a verified answer; the rate limiter admits new clients when its
  table is full; pages offer a reload after a deploy instead of reloading, and assets are versioned and cached
  immutably; Library polling retries after errors; the Library link is shown to every signed-in member). No migration
  (Flyway V54), so no backup was taken. The VM runs `integration-20261224-2f67c00` with
  `integration-20261224-00b784a` kept for rollback. On both: initializers exit 0, structured 401 on the three APIs,
  stamped assets served as `immutable`, ablation and router off, no error logs. No paid suite was run.
- The VM was updated in place to `00b784a` (code as `cb3cf15`: uploaded file names spell out non-ASCII letters;
  documentation) on 2026-12-24 after CI passed. No migration (Flyway stays at V54), so no backup was taken. It runs
  `integration-20261224-00b784a` with `integration-20261224-7dd0ce9` kept for rollback. Initializers exit 0,
  structured 401 on the three APIs, ablation and router off, no error logs. No paid suite was run.
- `dev_test_2` was updated to `cb3cf15` on 2026-12-24 after CI passed (uploaded file names spell out non-ASCII
  letters, "Prüfung.pdf" as "Pruefung.pdf"; documentation).
- The VM was updated in place to `7dd0ce9` (code as `03df9a4`: catalogs OpenReview, Hugging Face datasets, swisscovery
  and the RAG/IR choice; imported file names spelt out in ASCII) on 2026-12-24 after CI passed. No migration (Flyway
  stays at V54), so no backup was taken. It runs `integration-20261224-7dd0ce9` with `integration-20261224-06cf0cc`
  kept for rollback. Initializers exit 0, structured 401 on the three APIs, the new catalog options served, catalog
  search on, ablation and router off, no error logs. No paid suite was run on the VM.
- `dev_test_2` was updated to `03df9a4` on 2026-12-24 after CI passed (catalogs OpenReview, Hugging Face datasets,
  swisscovery and the RAG/IR choice; imported file names keep non-ASCII letters spelt out). The paid `fedlex-live`
  suite passed there (6 calls, known CHF 0.0067; an earlier run, CHF 0.011, found the file-name bug).
- The VM was updated in place to `06cf0cc` (code as `d21abcf`: provider outages answered as a retryable 503,
  responses report `preset`, repeated-run ablation tooling) on 2026-12-24 after CI passed. No migration (Flyway stays
  at V54), so no backup was taken. It runs `integration-20261224-06cf0cc` with `integration-20261223-12fdbaa` kept for
  rollback. Initializers exit 0, structured 401 on the three APIs, ablation and router off, no error logs. No paid
  suite was run.
- `dev_test_2` was updated to `d21abcf` on 2026-12-24 after CI passed (provider 5xx, I/O failures and timeouts are
  answered as a retryable 503 instead of a 500; responses report `preset`), in its normal configuration (ablation and
  router off).
- A third, clean paid `ablation-live` run (A3, R, D) on `dev_test_2` on 2026-12-23 with the revised hard set: 54 / 56 /
  53 of 56, all 11 uncovered questions refused, no significant step, CHF 0.084, recorded in
  [docs/evaluation-results-2026-12-23.md](docs/evaluation-results-2026-12-23.md). `dev_test_2` was redeployed without
  ablation at the end.
- A second paid `ablation-live` run (A3, R, D) on `dev_test_2` on 2026-12-23 with the extended corpus, embedding cache
  cleared before each arm: 53 / 53 / 52 of 56, CHF 0.087 in total, recorded in
  [docs/evaluation-results-2026-12-23.md](docs/evaluation-results-2026-12-23.md). The hard set's first draft overlapped
  with older datasets and was revised afterwards. `dev_test_2` was redeployed without ablation at the end (ablation and
  router off).
- The VM was then updated in place to `12fdbaa` (Fedlex importer and catalog queries that match Fedlex's real data,
  Library anchor focus that survives a browser blur, ablation arm D, `RAG_ROUTER_*` passed through Compose with the
  router off) on 2026-12-23 after CI passed. No migration (Flyway stays at V54), so no backup was taken. It runs
  `integration-20261223-12fdbaa` with `integration-20261223-8e78e20` kept for rollback. Initializers exit 0, structured
  401 on the three APIs, the new `files.js` served, ablation and router off, no error logs. No paid suite was run.
- Paid evaluations on `dev_test_2` on 2026-12-23, recorded in
  [docs/evaluation-results-2026-12-23.md](docs/evaluation-results-2026-12-23.md): `paired-fairness-live` failed on one
  of 14 pairs (`name-holiday`, CHF 0.0080); `ablation-live` arms A3, R and D all 36 of 36 (CHF 0.0097, 0.0096 and
  0.0092). `dev_test_2` was switched to each arm and then redeployed without ablation (`e01b81b`; ablation and router
  off).
- Both were then updated in place to `8e78e20` (Library keeps keyboard focus when a refresh rearranges the page;
  aimed at the flaky `anEmptyLibraryLeadsWithTheUploadStep` smoke test, which still failed on CI until `e01b81b`) on 2026-12-23 after CI passed. Frontend only, no
  migration, so no backup was taken. The VM runs `integration-20261223-8e78e20` with `integration-20261223-7150a91`
  kept for rollback. On both: initializers exit 0, structured 401 on the three APIs, the new `files.js` served,
  Flyway V54, no error logs. No paid suite was run.
- Both were updated in place to `7150a91` (thesis proposals P3 erasure across diagnostics and answer caches, P5
  difficulty router off by default, P7 vector benchmark, P8 `mcp-live` suite, P9 provider-incident replay, P10 Fedlex
  connector and importer) on 2026-12-23 after CI passed. The VM runs `integration-20261223-7150a91` with
  `integration-20261222-13794b9` kept for rollback. Database backups taken just before:
  `~/backups/genai-rag-mvp-before-7150a91.dump` on the VM and
  `~/.local/share/genai-rag-mvp-backups/dev-test-2-before-7150a91.dump` on the workstation (both verified with
  `pg_restore -l`). On both: initializers exit 0, structured 401 on `/api/limits`, `/api/operating-mode` and
  `/api/ops/audit`, Fedlex assets served, Flyway V54, no error logs. The local P7 benchmark
  (`scripts/testing/vector-benchmark.sh`) passed with 0 permission leaks. The paid `mcp-live` suite then passed on `dev_test_2`
  on 2026-12-23 (protocol, tools list, tool error, 2 searches, 2 answers and 1 abstention; 22 calls, known
  CHF 0.00077), and on the VM the same day (22 calls, known CHF 0.00076).
- The VM was updated to `c3e0bac` (agent-rag-mvp parity phase G: hash-chained audit trail, kill switch, Studio memo
  sections, Compare, draft check, dark theme, resizable side panel, one stored copy per file) on 2026-12-21 after CI
  passed; it runs `integration-20261221-c3e0bac` with `integration-20261221-83ca86c` kept for rollback (`83ca86c` had
  been deployed after the `76948be` entry below and was not recorded here). A database backup taken just before is at
  `~/backups/genai-rag-mvp-before-c3e0bac.dump` on the VM (verified with `pg_restore -l`). Initializers exit 0,
  `/api/limits`, `/api/operating-mode` and `/api/ops/audit` return the structured 401, the new assets are served,
  Flyway V53, operating mode `NORMAL`, no error logs. No paid suite was run.
- `dev_test_2` was then updated in place to `19b8f02` (code identical to `c3e0bac`; HANDOFF only) on 2026-12-21, from
  Flyway V49 (`76948be`). A local database backup taken just before is in
  `~/.local/share/genai-rag-mvp-backups/dev-test-2-before-c3e0bac.dump` on the workstation (verified with
  `pg_restore -l`). Same checks as on the VM: initializers exit 0, structured 401 on the three APIs, new assets, Flyway
  V53, operating mode `NORMAL`, no error logs. No paid suite was run.
- Both were then updated to `76948be` (phases E, D and F: EPUB/RTF/HTML/JSON uploads, original PDF at the cited page,
  BibTeX, memo, suggested questions, 10 more catalogs with an automatic choice, open-text importers, MCP at `/api/mcp`,
  injection test set, feedback export) on 2026-12-21 after CI passed; the VM runs `integration-20261221-76948be` with
  `integration-20261219-91b8e15` kept for rollback. Health, initializers (exit 0), structured 401, Flyway V49, no error
  logs on both. The paid `corrective-live` suite passed on `dev_test_2` (33 of 33, including the 5 injection cases;
  189 calls, known CHF 0.0087); it was not run on the VM.
- `dev_test_2` was then updated to `b04127d` (temporary evaluation workspaces are deleted with their indexing jobs
  and documents) on 2026-12-20 after CI passed. Health, initializers (exit 0), structured 401, no error logs, Flyway V47;
  the two evaluation workspaces left behind earlier were removed by the first scheduled cleanup and its warnings stopped.
  The VM stays on `91b8e15`; it had no stuck evaluation workspaces and no cleanup warnings when checked.
- The VM was then updated to `91b8e15` (hard-retrieval questions in the paid evaluation; application unchanged) on
  2026-12-20 after CI passed; `integration-20261219-91b8e15` runs with `integration-20261219-f5c23eb` kept for rollback.
  The paid `corrective-live` suite passed there (28 of 28).
- `dev_test_2` was then updated to `206a812` (corrective lower threshold 0.01) for the paid `corrective-live` runs, and the
  VM to `f5c23eb` (provider rate limits answered as 503, paced evaluation) on 2026-12-19 after CI passed; the VM runs
  `integration-20261219-f5c23eb` with `integration-20261219-459f452` kept for rollback. Usual checks passed.
- Both were then updated in place to `459f452` (phases A, C and B: conversation, answer quality and scoping on Ask;
  the gateway relays through Apache HttpClient 5) on 2026-12-19 after CI passed; the VM runs
  `integration-20261219-459f452` with `integration-20261219-e5e06f7` kept for rollback. Health, initializers (exit 0),
  structured 401, new Ask assets, no error logs, Flyway V47; the proxy-upload lane returned 413 on `dev_test_2`.
- The VM was then updated in place to `e5e06f7` (corrective RAG and catalog search) on 2026-12-19 by re-running the
  release's compose command once Docker Hub's pull limit had reset; release folder `integration-20261219-e5e06f7`,
  `integration-20261219-2cae5fe` kept for rollback. Health, initializers (exit 0), structured 401, catalog assets,
  `RAG_CATALOG_ENABLED=true`, no error logs, Flyway V47.
- `dev_test_2` was then updated in place to `e5e06f7` (corrective RAG and catalog search) on 2026-12-19 after CI
  passed; health, initializer (exit 0), structured 401, catalog search refused without sign-in and CSRF (403), new
  assets, `RAG_CATALOG_ENABLED=true`, no error logs, Flyway V47. The VM deploy of `e5e06f7` failed twice on Docker Hub's
  unauthenticated pull limit (429 for `eclipse-temurin:27-jre`); nothing was recreated and the VM still runs
  `integration-20261219-2cae5fe`. Retry after the limit resets, or after `docker login` on the VM.
- The VM was then updated in place to `2cae5fe` (code identical to `36ea110`: redesign phases 4 and 5 and the 9444
  cleanup) on 2026-12-19 after CI passed; it runs `integration-20261219-2cae5fe` with `integration-20261219-eb9210a` kept
  for rollback. The redesigned client is now the only frontend on its port 4443; port 9444 and the `frontend-next`
  container are gone (the orphan was removed by hand). Health, initializers (exit 0), structured 401, new assets, the
  404 for the removed `files-budget.js`, no error logs and Flyway V47 all checked. Still to set by the owner:
  `RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL` on the VM.
- `dev_test_2` only was then updated in place to `36ea110` (removes the retired 9444 redirect from Keycloak, Compose and
  the evaluation helpers) on 2026-12-19; the Keycloak init exited 0, `/api/limits` returned the structured 401 and the
  logs had no errors. It was deployed before CI finished; the first CI run failed on the known JDK HttpClient NPE in the
  security-service relay test and was re-run.
- `dev_test_2` only was then updated in place to `5156e0b` (redesign phase 5: the redesigned client is the only frontend
  on 4443; the classic client, the `frontend-next` service and port 9444 are gone) on 2026-12-19 after CI passed; health,
  initializer, 401, asset and log checks passed, Flyway stays at V47, and the orphaned `frontend-next` container was
  removed by hand. The VM still runs `integration-20261219-eb9210a` (classic on 4443, Next on 9444) and has not been
  deployed since the owner stopped that deploy.
- `dev_test_2` only was then updated in place to `0fdc11b` (redesign phase 4: Admin as one long page) on 2026-12-19 after
  CI passed; health, initializer, 401, new-asset and log checks passed, Flyway stays at V47. The VM deploy was stopped by
  the owner after SSH to the VM failed; the VM still runs `integration-20261219-eb9210a`.
- Both were then updated in place to `eb9210a` (redesign phase 3: Library as one table for every signed-in user, wizard
  removed from Ask, budget moved to Admin) on 2026-12-19 after CI passed; the VM runs `integration-20261219-eb9210a` with
  `integration-20261218-aaed452` kept for rollback. Flyway stays at V47; the usual checks passed.
- Both were then updated in place to `aaed452` (redesign phase 2: source panel, Next How it works page, and a test-race
  fix after CI failed once on `8d96e8d`) on 2026-12-18; the VM runs `integration-20261218-aaed452` with
  `integration-20261218-f1f6d70` kept for rollback. Flyway stays at V47; the usual checks passed.
- Both were then updated in place to `f1f6d70` (Next client redesign phase 1, side navigation) on 2026-12-18 after CI
  passed; the VM runs `integration-20261218-f1f6d70` with `integration-20261218-05cbc17` kept for rollback. No migration;
  Flyway stays at V47. Same health, initializer, 401 and log checks as below, plus the new navigation assets served.
- Local `dev_test_2` and the `integration_test` VM were updated in place to commit `05cbc17` on 2026-12-18 (live processing
  progress and answer evidence), after CI passed on that commit. `dev_test_2` used `deploy-dev-test-2.sh`; the VM used
  `release-integration-test.sh main` without `--reset` and now runs release folder `integration-20261218-05cbc17`, with
  `integration-20261218-f83cc49` kept for rollback. Flyway moved from V46 to V47 (additive progress columns) on both;
  all services were healthy, both one-shot initializers exited 0, the unauthenticated `/api/limits` returned the
  structured 401, the new frontend assets were served, and the logs showed no errors. No authenticated or
  provider-charged check was run, so the citation rule's effect on real answers is still unmeasured.
- Paper import (`POST /api/uploads/arxiv` and `/doi`, see the [rag-service README](rag-services/rag-service/README.md)) is on by
  default in `compose.yaml` since `588b8f2`. An environment file that sets `RAG_SCHOLARLY_IMPORT_ENABLED=false` overrides it,
  and DOI import also needs `RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL`. Nothing was imported from the real arXiv during the rollout.
- `integration_test` uses its own `.env.integration_test` and
  `compose.integration_test.yaml`, runs Keycloak in production mode, and is
  accessed only through SSH port 22 with loopback service forwards. Its Compose
  project and persistent volumes are named `genai-rag-mvp-integration`.
- The optional `ragas-service` persists private Operations evaluation jobs in
  `ragas-data`. It has no public port; `rag-service` authenticates its token and
  exposes workspace-scoped `/api/ops/ragas/*` endpoints to the Operations UI.
  Infomaniak is used for both RAG answer generation and RAGAS judging; MLX is no
  longer part of the RAGAS workflow.
- Source cleanup removed the retired `dev_test` and preprod Compose/environment
  configurations and their active test runbooks; it did not stop the running
  `dev_test_2` stack or modify any remote deployment.
- Preprod may run an older release or configuration. Verify the actual release,
  images, migrations, identity setup and backups before making changes.
  Historical preprod records are in the [archived handoff](docs/history/handoff-2026-12-07.md#preprod-operations-gui-rollout).
- Source/demo removal does not prove that historical documents or other records
  were removed from PostgreSQL, RustFS or backups. Identify ownership and obtain
  approval before deleting persisted data.

## Important operational limits

- Model roles are deployment-configured; offline doubles are for testing, not
  answer-quality measurement. Live Infomaniak evaluations can incur charges.
- Optional RAG Q/A enrichment is disabled by default. When enabled, indexing can
  make two or three bounded structured-model passes per enriched chunk plus
  adjacent-chunk context, so ingestion cost and latency increase. Existing
  documents require reprocessing to gain enrichment.
- Backups and end-to-end restoration remain manual; an archive listing alone
  does not prove a successful restore.
- The base Compose configuration requires the extractor service.
  Direct Docling extraction also exists; removing the service requires a
  separate assessment of isolation, concurrency and deployment impacts.
- V43 tracks temporary evaluation workspaces and pending object deletions.
  Drain evaluations before upgrading: older workers do not send heartbeats.
  Check `evaluation_runs.error_type`, `evaluation_workspaces` and
  `pending_object_deletions.attempts` for interrupted runs and cleanup backlog.
- Drain old writers before V44. New uploads reserve keys for five minutes;
  locked reservations are skipped even after that deadline. V44 recovers
  unpublished staging keys on future terminal transitions. It does not scan
  RustFS for historical orphans. Verify on disposable data in dev_test_2 first.
- Keep credentials in ignored environment files and do not deploy, delete
  stored data, or change infrastructure without explicit approval.

Older, potentially contradictory notes are preserved in the
[historical handoff](docs/history/handoff-2026-12-07.md); they are not current
operating instructions.

## Developer tooling

External AI-team workflows are maintained in
[begics/virtualTeam](https://github.com/begics/virtualTeam). This repository
keeps only its project-specific `.devteam/profile.json` integration metadata.
