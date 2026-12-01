create table feedback_classifications (
  feedback_id bigint primary key references answer_feedback(id) on delete cascade,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  failure_mode varchar(40) not null,
  confidence double precision not null,
  classified_at timestamptz not null default now()
);

create index feedback_classifications_workspace_mode_idx
  on feedback_classifications (workspace_id, failure_mode, classified_at desc);

create table knowledge_gaps (
  id bigserial primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  topic varchar(500) not null,
  representative_question varchar(10000) not null,
  unhelpful_count integer not null default 0,
  last_seen_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  unique (workspace_id, topic)
);

create index knowledge_gaps_workspace_count_idx
  on knowledge_gaps (workspace_id, unhelpful_count desc, last_seen_at desc);

create table prompt_versions (
  id bigserial primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  version varchar(40) not null,
  instruction text not null,
  status varchar(20) not null default 'ACTIVE'
    check (status in ('ACTIVE', 'CHALLENGER', 'RETIRED')),
  created_at timestamptz not null default now(),
  unique (workspace_id, version)
);

create table retrieval_configs (
  workspace_id uuid primary key references workspaces(id) on delete cascade,
  max_results integer not null default 5,
  candidate_results integer not null default 20,
  updated_at timestamptz not null default now()
);

create table improvement_events (
  id bigserial primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  event_type varchar(40) not null,
  detail jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now()
);

create index improvement_events_workspace_created_idx
  on improvement_events (workspace_id, created_at desc);
