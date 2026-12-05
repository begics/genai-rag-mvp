# Release and recovery checks

These are manual operator checklists, not evidence that backup automation or a
complete restore has been tested. Deployment, downtime, backup scheduling,
copying real data to a new destination, retention changes, and restoring over
live data require separate approval.

## Current deployment inventory (2026-12-05)

| Target | Application revision | Access | Latest checks |
| --- | --- | --- | --- |
| Local `dev_test_2` | `4bb190e`, Flyway V26 applied | `https://app.localhost:4443/`, then Sign in | Compose startup/readiness, app and identity HTTP 200; no local test suites |
| Private preprod | `41fd5b5`, optimization V26 not rolled out | `https://app.localhost/` through SSH loopback forwarding to remote 443 | Running app/frontend health confirmed; candidate-source tests ran separately on the VM |

The local deployment used the existing deploy script and preserved persistent
volumes. The optimization commit is not pushed. Preprod configuration and images
were left unchanged; its RAG image ID is
`sha256:86c37c92d8f20762e4dd71411b7bb1de6f5f8dfcada2c56166b6e8c4f8765bfa`
and frontend image ID is
`sha256:6a08c714b431d47111c27f0da27fdc2c748d626455a08e53e898ee1893c7630a`.
Reinspect these before rollout; this inventory is not a permanent health claim.

For preprod browser access, keep the following tunnel running, provided local
port 443 is free and your SSH account can bind it:

```sh
ssh -N -L 127.0.0.1:443:127.0.0.1:443 infomaniak
```

Do not substitute a different callback port without configuring Keycloak's
exact redirect URI. The automated preprod runner handles its temporary callback
entry separately. Do not expose the VM's app publicly to avoid using a tunnel.

The next preprod optimization rollout and paid paired application gate require
separate authorization. V26 adds observed future-call pricing and does not
backfill historical usage. Candidate test results do not replace deployment
smoke or recovery verification.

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
