create table rag_quality_evaluations (
  diagnostic_id uuid primary key references query_diagnostics(id) on delete cascade,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  status varchar(12) not null check (status in ('SKIPPED', 'PROCESSING', 'COMPLETED', 'FAILED')),
  sampled_at timestamptz not null default now(),
  evaluated_at timestamptz,
  relevance_score smallint check (relevance_score between 0 and 4),
  groundedness_score smallint check (groundedness_score between 0 and 4),
  citation_support_score smallint check (citation_support_score between 0 and 4),
  concern varchar(32) check (concern in (
    'NONE', 'LOW_RELEVANCE', 'UNSUPPORTED_CLAIMS', 'CITATION_MISMATCH', 'INSUFFICIENT_EVIDENCE', 'OTHER')),
  judge_model varchar(160),
  input_tokens integer check (input_tokens is null or input_tokens >= 0),
  output_tokens integer check (output_tokens is null or output_tokens >= 0),
  check (status <> 'COMPLETED' or (
    evaluated_at is not null and relevance_score is not null and groundedness_score is not null
    and citation_support_score is not null and concern is not null))
);

create index rag_quality_evaluations_workspace_date_idx
  on rag_quality_evaluations(workspace_id, evaluated_at desc)
  where status = 'COMPLETED';
create index rag_quality_evaluations_sampled_status_idx
  on rag_quality_evaluations(sampled_at, status);