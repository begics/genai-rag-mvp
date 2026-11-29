alter table uploaded_objects
  add column idempotency_key_hash varchar(64),
  add column request_fingerprint varchar(64);

create unique index uploaded_objects_idempotency_idx
  on uploaded_objects (workspace_id, uploaded_by, idempotency_key_hash)
  where idempotency_key_hash is not null;

alter table indexing_jobs
  add column attempt_count integer not null default 0,
  add column next_attempt_at timestamptz,
  add column idempotency_key_hash varchar(64),
  add column request_fingerprint varchar(64);

create unique index indexing_jobs_idempotency_idx
  on indexing_jobs (workspace_id, submitted_by, idempotency_key_hash)
  where idempotency_key_hash is not null;

alter table indexing_jobs drop constraint indexing_jobs_status_check;
alter table indexing_jobs
  add constraint indexing_jobs_status_check check (
    status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT', 'AWAITING_APPROVAL',
               'COMPLETED', 'FAILED', 'DEAD_LETTER', 'REJECTED')
  );

alter table indexing_jobs drop constraint indexing_jobs_payload_check;
alter table indexing_jobs
  add constraint indexing_jobs_payload_check check (
    (
      status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT')
      and (
        (job_type = 'INDEX' and (object_key is not null or content is not null)
         and (not review_required or screened_at is null or reviewed_at is not null))
        or (job_type = 'REEMBED' and object_key is null and content is null)
      )
    )
    or (
      status = 'AWAITING_APPROVAL' and job_type = 'INDEX' and review_required
      and object_key is null and content is not null and screened_at is not null and reviewed_at is null
    )
    or (
      status = 'COMPLETED' and object_key is null and content is null
      and (job_type = 'REEMBED' or not review_required or (screened_at is not null and reviewed_at is not null))
    )
    or (status in ('FAILED', 'DEAD_LETTER', 'REJECTED') and object_key is null and content is null)
  );

alter table indexing_jobs drop constraint indexing_jobs_stage_check;
alter table indexing_jobs
  add constraint indexing_jobs_stage_check check (
    (status = 'QUEUED' and stage = 'QUEUED')
    or (status = 'PROCESSING' and stage in (
      'READING', 'TRANSCRIBING', 'OCR', 'VISUAL_ANALYSIS', 'ORIGINAL_REVIEW',
      'SCREENING', 'CHUNKING', 'EMBEDDING', 'SAVING', 'REINDEXING'
    ))
    or (status = 'RETRY_WAIT' and stage = 'RETRY_WAIT')
    or (status = 'AWAITING_APPROVAL' and stage = 'REVIEW_PENDING')
    or (status = 'COMPLETED' and stage = 'COMPLETED')
    or (status = 'FAILED' and stage in (
      'FAILED', 'READING', 'TRANSCRIBING', 'OCR', 'VISUAL_ANALYSIS', 'ORIGINAL_REVIEW',
      'SCREENING', 'CHUNKING', 'EMBEDDING', 'SAVING', 'REINDEXING'
    ))
    or (status = 'DEAD_LETTER' and stage = 'DEAD_LETTER')
    or (status = 'REJECTED' and stage = 'REJECTED')
  );

alter table indexing_jobs
  add constraint indexing_jobs_retry_check check (
    attempt_count >= 0
    and ((status = 'RETRY_WAIT' and next_attempt_at is not null)
         or (status <> 'RETRY_WAIT' and next_attempt_at is null))
  );

create index indexing_jobs_retry_due_idx on indexing_jobs (next_attempt_at, created_at)
  where status = 'RETRY_WAIT';
