-- Remembers which result an Idempotency-Key produced for requests that create a workspace or an incident note,
-- so a retry after a lost response returns the first result instead of creating a duplicate.
-- scope names what was created and where ("WORKSPACE", or "INCIDENT:<workspace id>").
create table create_requests (
  subject varchar(200) not null,
  scope varchar(80) not null,
  key_hash varchar(64) not null,
  request_fingerprint varchar(64) not null,
  result_id uuid not null,
  created_at timestamptz not null default now(),
  primary key (subject, scope, key_hash)
);

create index create_requests_created_idx on create_requests (created_at);
