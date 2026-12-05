create table ops_query_measurements (
  id bigserial primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  completed_at timestamptz not null default now(),
  duration_ms bigint not null check (duration_ms >= 0),
  succeeded boolean not null
);
create index ops_query_measurements_workspace_time_idx
  on ops_query_measurements(workspace_id, completed_at);
create index ops_query_measurements_time_idx on ops_query_measurements(completed_at);
