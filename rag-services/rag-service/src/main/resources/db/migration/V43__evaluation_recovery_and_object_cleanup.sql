alter table evaluation_runs
  add column heartbeat_at timestamptz not null default now(),
  add column scoring_job_id uuid,
  add column scoring_workspace_id uuid;

create index evaluation_pending on evaluation_runs(heartbeat_at)
  where status in ('QUEUED','COLLECTING','SCORING');

create table evaluation_workspaces (
  workspace_id uuid primary key references workspaces(id) on delete cascade,
  run_id uuid references evaluation_runs(id) on delete set null,
  owner_subject varchar(255) not null,
  retry_at timestamptz not null default now() + interval '1 minute'
);

create table pending_object_deletions (
  object_key text primary key,
  retry_at timestamptz not null default now(),
  attempts integer not null default 0
);
create index pending_object_deletions_due on pending_object_deletions(retry_at);

-- Capture the committed row, not a potentially stale read made before cancellation.
create function queue_index_artifacts() returns trigger language plpgsql as $$
begin
  insert into pending_object_deletions(object_key)
    select ref from (values (old.content_ref), (old.chunks_ref)) refs(ref)
    where ref in ('approved-text/' || old.workspace_id || '/' || old.id || '.txt',
                  'approved-chunks/' || old.workspace_id || '/' || old.id || '.json')
    on conflict do nothing;
  return null;
end;
$$;

create trigger cleanup_index_artifacts after update of status on indexing_jobs
  for each row when (new.status in ('DEAD_LETTER','FAILED','CANCELLED','COMPLETED','REJECTED')
    and old.status is distinct from new.status)
  execute function queue_index_artifacts();
