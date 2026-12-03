create table workspaces (
  id uuid primary key,
  name varchar(120) not null,
  created_at timestamptz not null default now()
);

create table workspace_members (
  workspace_id uuid not null references workspaces(id) on delete cascade,
  subject varchar(200) not null,
  role varchar(20) not null check (role in ('OWNER', 'MEMBER')),
  created_at timestamptz not null default now(),
  primary key (workspace_id, subject)
);

create table uploaded_objects (
  object_key varchar(1000) primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  uploaded_by varchar(200) not null,
  uploaded_at timestamptz not null default now(),
  idempotency_key_hash varchar(64),
  request_fingerprint varchar(64)
);

create unique index uploaded_objects_idempotency_idx
  on uploaded_objects (workspace_id, uploaded_by, idempotency_key_hash)
  where idempotency_key_hash is not null;

create table indexing_jobs (
  id uuid primary key,
  source varchar(500) not null,
  object_key varchar(1000),
  content text,
  content_ref varchar(1000),
  chunks_ref varchar(1000),
  status varchar(20) not null,
  stage varchar(30) not null,
  chunk_count integer not null default 0,
  error_message varchar(1000),
  job_type varchar(20) not null default 'INDEX',
  workspace_id uuid not null references workspaces(id),
  submitted_by varchar(200),
  review_findings jsonb not null default '[]'::jsonb,
  screened_at timestamptz,
  reviewed_by varchar(200),
  reviewed_at timestamptz,
  indexed_document_id varchar(36),
  indexed_at timestamptz,
  review_required boolean not null default false,
  traceparent varchar(55),
  attempt_count integer not null default 0,
  next_attempt_at timestamptz,
  idempotency_key_hash varchar(64),
  request_fingerprint varchar(64),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint indexing_jobs_status_check
    check (status in (
      'QUEUED', 'PROCESSING', 'RETRY_WAIT', 'AWAITING_APPROVAL',
      'COMPLETED', 'FAILED', 'DEAD_LETTER', 'REJECTED'
    )),
  constraint indexing_jobs_payload_check check (
    (
      status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT')
      and (
        (job_type = 'INDEX' and (object_key is not null or content is not null
                                 or content_ref is not null or chunks_ref is not null)
         and (not review_required or screened_at is null or reviewed_at is not null))
        or (job_type = 'REEMBED' and object_key is null and content is null
            and content_ref is null and chunks_ref is null)
      )
    )
    or (
      status = 'AWAITING_APPROVAL' and job_type = 'INDEX' and review_required
      and object_key is null and (content is not null or content_ref is not null)
      and chunks_ref is null
      and screened_at is not null and reviewed_at is null
    )
    or (
      status = 'COMPLETED' and object_key is null and content is null
      and content_ref is null and chunks_ref is null
      and (job_type = 'REEMBED' or not review_required or (screened_at is not null and reviewed_at is not null))
    )
    or (status in ('FAILED', 'DEAD_LETTER', 'REJECTED')
        and object_key is null and content is null and content_ref is null and chunks_ref is null)
  ),
  constraint indexing_jobs_stage_check check (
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
  ),
  constraint indexing_jobs_retry_check check (
    attempt_count >= 0
    and ((status = 'RETRY_WAIT' and next_attempt_at is not null)
         or (status <> 'RETRY_WAIT' and next_attempt_at is null))
  )
);

create unique index indexing_jobs_idempotency_idx
  on indexing_jobs (workspace_id, submitted_by, idempotency_key_hash)
  where idempotency_key_hash is not null;

-- Knowledge-base tables owned by rag-service Flyway (V1, V2, V5, V7, V11, V13, V20).
create extension if not exists vector;

create table documents (
  id uuid primary key,
  source varchar(500) not null,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  document_type varchar(20) not null,
  created_at timestamptz not null default now()
);

create table chunks (
  id bigserial primary key,
  document_id uuid not null references documents(id) on delete cascade,
  chunk_no integer not null,
  content text not null,
  embedding halfvec(3),
  embedding_model varchar(200),
  search_vector tsvector generated always as (to_tsvector('simple', content)) stored,
  size_bytes bigint not null default 0,
  unique(document_id, chunk_no)
);
