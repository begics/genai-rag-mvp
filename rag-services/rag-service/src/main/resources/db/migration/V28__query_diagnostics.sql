create table query_diagnostics (
  id uuid primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  trace_id varchar(32),
  detail jsonb not null,
  created_at timestamptz not null default now()
);
create index query_diagnostics_workspace_created_idx
  on query_diagnostics(workspace_id, created_at);
create index query_diagnostics_trace_idx on query_diagnostics(trace_id);
create index query_diagnostics_created_idx on query_diagnostics(created_at);
alter table answer_feedback add column diagnostic_id uuid
  references query_diagnostics(id) on delete set null;
