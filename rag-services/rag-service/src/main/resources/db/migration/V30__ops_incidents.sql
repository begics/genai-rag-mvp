create table ops_incidents (
  id uuid primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  signal_type varchar(16),
  signal_id bigint,
  stage varchar(16) not null,
  symptom varchar(2000) not null,
  cause varchar(4000) not null,
  action varchar(4000) not null,
  verification varchar(4000) not null,
  follow_up varchar(4000) not null,
  status varchar(16) not null,
  created_by varchar(200) not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check ((signal_type is null and signal_id is null) or
         (signal_type in ('FEEDBACK', 'QUERY_FAILURE') and signal_id is not null)),
  check (stage in ('unknown', 'upload', 'scan', 'extract', 'screen', 'review', 'chunk',
                   'embed', 'index', 'access', 'plan', 'search', 'rerank', 'answer', 'check', 'respond')),
  check (status in ('OPEN', 'RESOLVED'))
);
create index ops_incidents_workspace_updated_idx on ops_incidents(workspace_id, updated_at desc);
create unique index ops_incidents_signal_idx
  on ops_incidents(workspace_id, signal_type, signal_id) where signal_id is not null;
