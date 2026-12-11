create table evaluation_runs (
  id uuid primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  owner_subject varchar(255) not null,
  dataset varchar(120) not null,
  mode varchar(16) not null check (mode in ('RAGAS', 'GOLDEN', 'ALL')),
  status varchar(20) not null check (
    status in ('QUEUED', 'COLLECTING', 'SCORING', 'COMPLETED', 'FAILED', 'CANCELLED')),
  created_at timestamptz not null default now(),
  started_at timestamptz,
  finished_at timestamptz,
  git_sha varchar(80),
  dataset_sha256 char(64),
  answer_model varchar(160),
  evaluator_model varchar(160),
  total_cases integer not null default 0,
  completed_cases integer not null default 0,
  report jsonb,
  error_type varchar(160),
  events jsonb not null default '[]'::jsonb
);

create index evaluation_runs_workspace_created_idx
  on evaluation_runs(workspace_id, created_at desc);

create table evaluation_run_records (
  id bigserial primary key,
  run_id uuid not null references evaluation_runs(id) on delete cascade,
  case_id varchar(200) not null,
  dataset varchar(120) not null,
  mode varchar(16) not null check (mode in ('RAGAS', 'GOLDEN')),
  passed boolean,
  record jsonb not null,
  detail jsonb not null default '{}'::jsonb,
  unique(run_id, dataset, case_id)
);

create index evaluation_run_records_run_idx on evaluation_run_records(run_id);
