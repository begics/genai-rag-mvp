-- Append-only audit trail (EU AI Act Art. 12 style record-keeping). Each row carries the SHA-256 of the previous row's
-- hash and its own fields, so a changed or removed row breaks the chain. Rows are never updated or deleted; there is
-- no foreign key to workspaces, so the record outlives a deleted workspace. Question text and document content are
-- never stored here.
create table audit_events (
  id bigserial primary key,
  occurred_at timestamptz not null default now(),
  actor varchar(200) not null,
  workspace_id varchar(64),
  action varchar(16) not null,
  target varchar(500) not null,
  status integer not null,
  previous_hash char(64) not null,
  hash char(64) not null unique
);

create index audit_events_occurred_idx on audit_events (occurred_at desc);

create function audit_events_append_only() returns trigger language plpgsql as $$
begin
  raise exception 'audit_events is append-only';
end;
$$;

create trigger audit_events_no_update before update or delete on audit_events
  for each row execute function audit_events_append_only();
