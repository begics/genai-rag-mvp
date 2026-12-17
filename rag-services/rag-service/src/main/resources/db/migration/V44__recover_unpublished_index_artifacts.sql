-- A PUT may have committed in RustFS without its reference reaching PostgreSQL.
-- The two keys are immutable per job. Never queue them on a retry transition.
create or replace function queue_index_artifacts() returns trigger language plpgsql as $$
begin
  if old.job_type = 'INDEX' then
    insert into pending_object_deletions(object_key) values
      ('approved-text/' || old.workspace_id || '/' || old.id || '.txt'),
      ('approved-chunks/' || old.workspace_id || '/' || old.id || '.json')
      on conflict do nothing;
  end if;
  return null;
end;
$$;

create trigger cleanup_deleted_index_artifacts after delete on indexing_jobs
  for each row when (old.status in ('QUEUED','PROCESSING','RETRY_WAIT','AWAITING_APPROVAL'))
  execute function queue_index_artifacts();
