# Release and recovery checks

These are manual operator checklists, not evidence that backup automation or a
complete restore has been tested. Deployment, downtime, backup scheduling,
copying real data to a new destination, retention changes, and restoring over
live data require separate approval.

## Kill switch and audit trail

**Operating mode** (Admin → Operating mode, or `PUT /api/ops/operating-mode` with `{"mode", "reason"}`; full access
only). Takes effect on every rag-service instance within three seconds.

| Mode | What still works | What is refused (503, `Retry-After: 300`) |
|---|---|---|
| Normal | everything | nothing |
| Warn | everything; every page shows the reason | nothing |
| Read-only | reading, questions, MCP, feedback, Admin | uploads, imports, catalog search, document changes, indexing requests, self-improvement |
| Suspended | reading, feedback, Admin | every other write, including questions; the indexing retry loop pauses |

Suspending needs a reason (everyone sees it) and a confirmation in Admin; the API answers 400 without one.
Use Suspended when a provider misbehaves or costs run away, Read-only during an index rebuild or a storage incident.

**Spend guard** (off by default; CHF 5 a month on the integration VM, set in `compose.integration_test.yaml`). With `RAG_SPEND_SUSPEND_AT_CHF` set above 0, rag-service checks every five minutes
and switches to Suspended, as `spend-guard` with the amounts as the reason, once this UTC month's known provider spend
reaches that amount. Known spend is the estimated cost of priced calls, so the bill can be higher. The guard acts once
a month: after an administrator switches back, it does not suspend again until the next month.

**Limits per account.** The gateway counts its per-minute limits per signed-in account, and per client address only
for requests without one, so people behind one address no longer share them. Accounts without full access may ask 200
questions a UTC day (`RAG_DAILY_QUESTIONS_PER_USER`, 0 turns the cap off); beyond that the gateway answers 429
`DAILY_LIMIT` until midnight UTC. These counts live in memory and start afresh when the gateway restarts.
`/api/ops/**`, `/api/csrf` and `/api/feedback` are never refused, so an administrator can always switch back.

**Audit trail** (Admin → Audit trail, or `GET /api/ops/audit?limit=`). Every signed-in non-GET call under `/api`
(except `/api/csrf`) and every download of a document's original or text is recorded with actor, workspace, method,
path and status. Rows are hash-chained (SHA-256 over the previous hash and the row) and a database trigger refuses
UPDATE and DELETE on `audit_events`. The view recomputes the chain and names the first broken record; the download is
the JSON the view shows. A broken chain means rows were changed outside the application: treat it as an incident.
Someone who can rewrite the whole table can recompute every hash, so the newest link is also kept outside the
database: rag-service logs it hourly (`Audit chain head id=… hash=…`), and `backup.sh` writes it to the manifest and
checks that the head of the previous backup is still in the trail (`audit_check`, with a warning on a mismatch).

## Database accounts and networks

`DATABASE_USERNAME` owns the schema and is used by Flyway only. The application runs as `rag_app`, which can read and
write rows but not change tables, and can only add to `audit_events`. Flyway's last step creates the role and renews
its rights at every start; its password is derived from `DATABASE_PASSWORD`, so there is nothing to configure, and
changing `DATABASE_PASSWORD` changes both. `RAG_DATABASE_RUNTIME_ROLE` renames the role; set to an empty value it turns
the split off, for a database whose account may not create roles. rag-service still holds the owner's password for
Flyway, so this limits what an SQL injection or a mistake can do, not what someone with control of the process can.

Compose splits the stack into four networks: `edge` (Traefik, frontend, gateway, Keycloak), `rag-network` (the
application and its stores), and `parse` and `cache`, which have no way out and hold Docling and Redis with only the
services that call them. On `dev_test_2` Traefik also joins `rag-network`, for the agent-rag-mvp page. Containers
receive only the variables `compose.yaml` lists.

## Watching a stack

`scripts/ops/watch.sh` checks a stack once, on its Docker host, and prints one line per problem: stopped or unhealthy
containers, 5xx answers, failed indexing, known provider spend, an operating mode other than Normal, disk space and
backup age. Its exit status is 1 when there is something to report. With `RAG_ALERT_URL` set it also sends those lines
as plain text, for example to an ntfy topic. It cannot report that its own host is down.

It is not scheduled anywhere; that is the owner's decision. An example crontab line for the VM, every 15 minutes:

```
*/15 * * * * RAG_ALERT_URL=https://ntfy.example/your-topic sh "$HOME/releases/<release>/scripts/ops/watch.sh" >/dev/null
```

## Sign-in hardening

`admin-init.sh` applies these on every start, also to an existing realm;
`sh scripts/testing/test-keycloak-init.sh` checks them against a throwaway
Keycloak (CI runs it with the image build).

- Brute-force detection in the `rag` and `master` realms: ten wrong passwords
  lock the account for a minute, doubling up to 15 minutes. The lock is never
  permanent, so a stranger cannot shut the administrator out for good.
- Login events and admin events (without request bodies) in the `rag` realm,
  kept for 30 days. Read them in the Keycloak admin console under *Events*.
- `KEYCLOAK_REALM_ADMIN_PASSWORD` gives the application administrator its own
  password. Without it, the application administrator and the Keycloak master
  administrator share one password, and the init container prints a warning.
  The live suites sign in with it when it is set.

Owner actions that the scripts do not take, because they change how people
sign in:

- Require a one-time code for the administrator: in the `rag` realm, add the
  *Configure OTP* required action to the administrator account. Live suites
  sign in with a password only, so run them with a separate test administrator
  or switch OTP off for the run.
- Keep the Keycloak admin console off the public host: serve it on a separate
  hostname (`KC_HOSTNAME_ADMIN`) that the reverse proxy does not route, or
  block `/admin` on the auth host in Traefik.

## Advisory per-user API budgets

The Files page shows the current UTC calendar month's recorded estimated CHF
usage across workspaces and the account's monthly advisory budget. No default
amount is set: a user requests a total monthly amount on Files, and an
administrator approves or rejects the pending request on the same page. An
approved increase persists across months. One request per user can be pending.
Reaching the budget displays a warning but does not stop provider operations.

The ledger associates new authenticated provider calls with the requesting
subject; indexing and re-embedding jobs retain their submitting subject for
asynchronous execution and retries, including after a restart. Existing calls
and jobs are not retroactively attributed. Some provider operations, unknown
prices, missing usage, and provider retries are not fully accounted for, so
the recorded amount is not a complete bill, spending cap, or proof that the
user is below budget. Provider invoices remain authoritative. The budget UI
requires migration V33, which both maintained environments have applied.

## Deployment inventory

[HANDOFF](../HANDOFF.md) records each deployment: the revision, the release folder kept for rollback, the Flyway
version, any backup taken and the checks run. This table lists only what does not change between releases, so it
cannot go stale.

| Target | Access | Deploy with | Post-deploy checks |
| --- | --- | --- | --- |
| Local `dev_test_2` | `https://app.localhost:4443/`, then Sign in | `scripts/local-development/deploy-dev-test-2.sh` (builds the working tree) | Initializers exited 0; signed out, `/api/limits`, `/api/operating-mode` and `/api/ops/audit` return the structured 401; new assets served; no `rag-service` errors |
| `integration_test` VM | SSH to the VM, then its loopback port 4443 | `scripts/local-development/release-integration-test.sh main` (new release folder; the previous one is kept) | The same, run on the VM; the step-by-step version is in the [HOWTO](HOWTO.md#for-operators) |

A private preprod environment was last recorded in the handoff of 2026-12-07; this repository no longer contains its
Compose overlay, test runner or runbook, and changes here did not touch it. Its last recorded state is in the
[archived handoff](history/handoff-2026-12-07.md#preprod-operations-gui-rollout).

## Release inventory and rollout

1. Identify the target Compose project, active release directory, overlays,
   enabled profiles, and intended Git commit. Inspect each running container's
   Compose working-directory label, configured image reference, image ID, and
   health or exit status. Containers in the same project can have been
   recreated from different release directories.
2. Compare running image IDs against the currently tagged local images and
   compare external image references with the intended digest-pinned Compose
   definitions. A mutable tag can point to an image other than the one a
   running container uses. Image IDs and registry manifest digests can be
   different kinds of digest; resolve the platform-specific image before
   treating them as equivalent. A local image without a revision label does
   not prove which commit it contains.
3. Before an approved rollout, record the old image IDs, release directory,
   overlays, relevant one-shot initializer status, and a tested rollback path.
   Validate configuration without printing environment values. Take and
   verify backups when the change can affect persistent state or schemas.
   Database schema upgrades may require restoring a compatible backup; an
   image rollback alone is not necessarily safe.
4. Apply only the approved service changes. Check service health and wait for
   the relevant one-shot initializers to finish with exit status zero;
   `docker compose up --wait` alone is not proof that they completed. Run
   the approved authenticated smoke checks. They use synthetic data and may
   incur provider charges. Record failures and stop instead of proceeding
   past a failed health or smoke check.

Do not capture `docker inspect` output wholesale or print rendered Compose
configuration: both may contain credentials. Restrict reports to selected
non-secret fields.

## Handling an answer or indexing incident

This is a manual workflow, not an alerting system (see [Watching a stack](#watching-a-stack)). Operations lists up to 100
untriaged down-votes and recorded execution failures in the selected period,
and up to 100 workspace incident notes (open first, then recently updated). Failed measurements
do not include a question or error reference; newly recorded generation failures link
to the workspace diagnostic while it is retained. Other failures may lack a diagnostic. Requests rejected
before execution or failures to record are absent. A missing diagnostic is not
evidence that nothing failed.
New failed attempts can additionally record the observed planner call, search
(including preparation, embeddings and deduplication), or rerank stage and its
elapsed time. This identifies where an exception propagated, not its root cause;
older failures and failures outside these scopes remain unclassified.
New retrieval tuning, direct setting changes and prompt promotions record old
and new values in the same transaction as the update; application writes for
a workspace are serialized and the old value is read without the settings
cache. Older tuning events record an input and proposal that may be stale.
Older direct setting changes and prompt promotions record only the new value;
their previous values are unavailable, not inferred. Direct database writes
outside the application do not participate in this change history. During a
rolling upgrade, older application instances also do not take these locks, so
history is only guaranteed after all settings writers run the updated version.
Operations also shows failed, rejected and stopped states among the 20 most
recently updated file jobs from the Files API; they are not filtered by the selected period, and a rejection
or cancellation is not necessarily a failure. Only unambiguous recorded stages
are mapped; other job stages remain unknown.

1. **Notice.** Record the time, workspace, observed symptom and any error
   reference or answer diagnostic ID. A user's unhelpful rating is feedback,
   not proof that an answer is incorrect. Check indexing job status in Files
   for upload or document-processing problems.
2. **Diagnose.** Inspect the cited passages and, when available, the
   workspace-scoped `GET /api/query-diagnostics/{id}` record or authorized
   application traces. Diagnostics expire after seven days and cover
   generation, not every failure before it. Newly recorded diagnostics include
   search (including preparation, embeddings and deduplication), reranking,
   answer-model and grounding-check durations when attempted; other stages and
   older diagnostics lack timings. New agent diagnostics also include the
   planner model and planner-call duration, excluding document listing and
   subsequent workspace plan validation; structured-output validation performed
   by the planner is included. Failures before generation do not have a
   diagnostic. Choose a stage only after investigating; stage-specific suggestions
   are advisory and do not automatically change configuration. Treat questions,
   excerpts and diagnostics as private workspace data.
3. **Fix.** Identify the failing stage before choosing a deliberate action:
   correct and approve a source, adjust an authorized setting, or consider a
   release rollback. Do not equate grounding with factual correctness.
   Rollback requires separate approval and the release inventory above;
   reverting an image alone may be unsafe after a schema migration.
4. **Verify.** Reproduce with synthetic or approved data and rerun the
   relevant check on the approved target. Record the revision, scenario and outcome.
   Provider calls can incur charges: account for measured and unknown costs,
   including failed or interrupted runs.
5. **Write down.** In Operations, create a workspace incident note and capture
   the symptom, cause if known, action, verification result and follow-ups;
   mark it resolved only after verification. Manually selected stages drive
   the debrief map and are not an automatic diagnosis. Hollow map markers mean
   that no linked item is present in the limited results, not that a stage is
   healthy; untriaged signals and unassigned stages remain unknown. Notes are visible to
   workspace members and persist until the workspace is deleted; linked source
   feedback or execution measurements may expire independently. Do not put
   credentials, private documents or sensitive excerpts in notes, public issues
   or logs.

## Recovery inventory

| State | Location | Recovery considerations |
| --- | --- | --- |
| RAG workspaces, document metadata, chunks, vectors, jobs, feedback and Flyway history | `postgres`, `rag-data` | Restore with compatible PostgreSQL/pgvector and application versions. |
| Original uploads and indexing artifacts | RustFS `rustfs-data`, application bucket | Database `uploaded_objects.object_key` and non-null job `object_key`, `content_ref`, and `chunks_ref` can reference objects. Text-only indexed documents need not have stored originals. |
| Preprod Keycloak identities and realm state | `keycloak-db`, `keycloak-db-data` | Local development uses a different Keycloak data store; schema changes may make image-only rollback unsafe. |
| Langfuse state | `langfuse-postgres-data`, `langfuse-clickhouse-data`, and RustFS `langfuse-events` / `langfuse-media` buckets | Preserve compatible versions, encryption keys and the related stores together. The Langfuse Redis queue can contain in-flight work; decide how to drain or account for it. |
| Application cache | `redis` | Treat as disposable only after confirming application behavior for the selected release. |

Select an owner, backup destination, encryption and key custody, access
controls, retention, recovery point and recovery time objectives before
operationalizing this procedure. Keep secret material separately protected;
never write it into a release manifest or test report.

## Storage accounts

RustFS has one account per service. The one-shot `s3-init` creates them
(`platform-core/storage/init-storage.sh`) and is the only container besides
RustFS that receives `S3_ACCESS_KEY` / `S3_SECRET_KEY`:

| Account | May |
| --- | --- |
| `rag-service` | list the document bucket; read, write and delete its objects |
| `extractor-service` | read an object by its key; write below `extracted/`; not list, delete or overwrite uploads |

`s3-init` generates each secret once and writes it to a volume only that
service mounts (`s3-rag-service`, `s3-extractor-service`, at `/run/storage`).
To replace the secrets, remove both volumes while the stack is down and start
it again; documents are not affected. Outside Compose the services read
`S3_ACCESS_KEY` and `S3_SECRET_KEY` as before. The optional Langfuse overlay
still uses the root key.

## Images

CI builds and tests the seven application images and pushes them to
`ghcr.io/<owner>/<repository>/<service>`: first as `ci-<commit>`, then, once
every CI job has passed, the same image as `<commit>`. The VM release pulls
that tag, records the digests in the release's `images.env`, runs them without
building, and afterwards removes published images that neither this nor the
previous release names. The images hold code only, no settings, and are for
amd64; `dev_test_2` still builds from the working tree.

## Scripted backups and restore drill

- `scripts/ops/backup.sh` runs on the Docker host of a stack. It writes
  `rag.dump` (pg_dump of the RAG database, checked with `pg_restore -l`),
  `rustfs.tar.gz` and `keycloak.tar.gz` (the volumes, copied while the
  container is paused for a few seconds), a `manifest.txt` with the release,
  Flyway version and images, and `SHA256SUMS`. The database is dumped first,
  so every object it references was already stored. It keeps the newest five
  backups (`--keep`) in `~/backups/genai-rag-mvp`, mode 700. Langfuse is not
  included.
- `release-integration-test.sh` runs it on the VM before every release; a
  failed backup stops the release before anything changes. `--reset` always
  takes the backup first, and `--skip-backup` is refused with it.
- `scripts/ops/fetch-backup.sh` copies the newest VM backup to
  `~/.local/share/genai-rag-mvp-backups` on the workstation and checks it.
- `scripts/ops/restore-drill.sh <backup>` restores into throwaway containers
  on an internal network and checks the checksums, the database restore with
  pgvector and the recorded Flyway version, that every object the database
  references is in the RustFS copy, and that Keycloak serves the `rag` realm
  from the copied data. It fails on a corrupted file and on a missing object.

Still the owner's decision, so not set up: a schedule (cron or a systemd
timer) on the VM, an encrypted destination off the VM other than the
workstation, and how long copies are kept there.

## Manual backup and isolated restore rehearsal

1. Obtain explicit approval for the data, destination and any downtime.
   Identify all writers, including application indexing workers, uploads,
   Keycloak, Langfuse ingestion and external clients. Quiesce or otherwise
   coordinate them for a consistent recovery point across PostgreSQL and
   RustFS; independent online snapshots do not automatically form a
   consistent pair. Record the recovery point, versions, migration history
   and what was included without recording document contents.
2. Capture protected PostgreSQL backups for the relevant databases and a
   compatible RustFS backup for all selected buckets and required object
   versions and metadata. Use a storage-aware method whose restoration of
   metadata and versions has been verified; copying a live RustFS volume or
   assuming an S3 sync preserves everything is not sufficient. Back up
   Langfuse's ClickHouse and object stores with a compatible, coordinated
   method if trace recovery is required. Record in-flight work and exclusions.
3. Restore only into a separately named, isolated environment with fresh
   volumes, private networking, no production credentials or provider
   access, and versions compatible with the backup. Verify target names and
   endpoints before restoring. Never point a rehearsal at live volumes or
   databases. Preserve the backup unchanged.
4. Verify PostgreSQL restore completion, Flyway history, pgvector availability,
   workspace membership and representative indexed data. In the isolated
   object store, verify that representative uploaded-object keys and non-null
   job artifact references resolve and that object metadata and content match
   the backup. Check that approvals and workspace boundaries remain intact.
   Exercise representative reads and recovery of queued jobs with synthetic
   data before permitting any external access.
5. If included, verify Keycloak realm/users and sign-in against the isolated
   application, and verify Langfuse records and media with the matching keys.
   Record observed recovery time, recovery point, missing objects, skipped
   stores and failures. Archive-listing or a successful database dump alone
   is not a restore test. Clean up rehearsal resources only under the
   separately approved retention and deletion policy.

The Keycloak restore previously rehearsed for an upgrade does not establish
recovery of the RAG database, RustFS or Langfuse.
