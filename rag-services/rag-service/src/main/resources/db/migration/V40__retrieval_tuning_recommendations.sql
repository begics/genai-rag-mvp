create table retrieval_recommendations (
  id uuid primary key,
  workspace_id uuid not null references workspaces(id) on delete cascade,
  base_max_results integer not null,
  base_candidate_results integer not null,
  proposed_max_results integer not null,
  proposed_candidate_results integer not null,
  status varchar(20) not null default 'PENDING'
    check (status in ('PENDING', 'APPLIED', 'REJECTED')),
  created_at timestamptz not null default now(),
  decided_at timestamptz,
  decided_by varchar(255),
  check ((status = 'PENDING' and decided_at is null and decided_by is null)
      or (status <> 'PENDING' and decided_at is not null and decided_by is not null))
);

create index retrieval_recommendations_workspace_status_created_idx
  on retrieval_recommendations (workspace_id, status, created_at desc);
