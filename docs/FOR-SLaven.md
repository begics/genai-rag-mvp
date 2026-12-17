# Why evaluation and cleanup need different guarantees

## What went wrong

The collector originally joined dataset hashes with colons. The database
expected a single 64-character SHA-256 value. Two datasets produced 129
characters, but the unit test for “all” had only one available dataset and a
mock database. Both choices hid the problem. The new test uses two inputs;
the store test uses the actual Flyway schema in disposable PostgreSQL.

Widening the column would have made storage depend on the number of datasets.
Instead, `EvaluationDatasetCatalog` hashes a sorted list of IDs and digests.
Document bytes are hashed separately so the manifest does not need a second
copy of every file. Changing an expected answer changes the digest too:
otherwise changing the exam's answer key looks like a change in model quality.
Each dataset gets its own workspace so its search results don't depend on
what the previous dataset uploaded.

## Judge the decision, not the wording

“The indexed sources confirm the fee is $900” passed the old refusal check.
`GoldenAssertionEvaluator` now consumes `QueryExecutionResult`, not a list
of English phrases. No evidence earns a pass on a negative case; a rejected
draft does not. This is deliberately strict. A model-written refusal classified
as an ordinary answer does not earn credit. Required terms on positive cases
remain a regression check, not a proof that the answer is factually correct.

## What a crash leaves behind

The database remembers a run; a Java executor forgets it on restart. V43 adds
a heartbeat, a record of temporary workspaces and the submitted scoring job ID.
A missing heartbeat for five minutes fails the run instead of repeating a
possibly paid operation. This sacrifices automatic completion to avoid duplicate
charges. A remote judge may still finish. Operators should inspect the stored
job ID before deciding to submit a new run. The heartbeat measures worker
process availability, not forward progress of every provider call.

## Why cleanup can retry

PostgreSQL cannot undo a RustFS delete. The upload path now commits a deletion
request with the database change before attempting physical deletion. A
background worker can retry even if that process exits. It can also repeat a
successful delete, so the object key must never point to a newer upload.
Random physical keys and a separate logical idempotency record make this
possible. The losing request in a concurrent upload must clean up only its own
object, never the winner's.

A rollback callback cannot run after a JVM dies. For random upload keys, we
therefore commit a cleanup request *before* writing. The upload transaction
locks that request and removes it when registration succeeds. If the process
dies, PostgreSQL releases the lock and restores the request. The five-minute
delay is a grace period, not the safety mechanism: cleanup skips locked rows,
and a late writer must stop if cleanup already claimed its key.

After a rejected batch, drop only reservations for files that never reached
the writer. Mark each file as attempted *before* calling RustFS: a timeout
can mean that the response was lost, not that the file was never stored.

For approved text and chunks we already know the names from the workspace
and job IDs. V44 queues both names even if neither reference was saved. A
missing object costs an extra delete, but guessing from nullable references
could leak a real object. The worker locks the job only around each PUT, so
cancellation waits for that write, not for extraction or model calls. A retry
can still use the previous attempt's files. Keep the SQL and writer naming
rules in sync whenever changing either one.

The lock also blocks ordinary heartbeat updates. A single slow PUT could
therefore delay renewals for every other job. Renewal and recovery now skip
locked rows. A busy claim stays in the heartbeat loop; a replaced claim does
not. Before unlocking, the writer renews from PostgreSQL's `clock_timestamp()`,
not `now()`, which would still show the start of the transaction.

## How to verify a similar change

Use Mockito to control operation ordering, Testcontainers for SQL constraints
and transaction behavior, and Playwright for what users see after refresh.
`./mvnw -o verify` uses cached dependencies; `sh scripts/testing/test.sh frontend`
uses the stubbed browser backend. Neither proves live model quality. Check
Compose's rendered values as well as Spring defaults: a deployment overlay
can silently override what the application's configuration file says.
