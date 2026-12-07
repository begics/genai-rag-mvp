create table demo_active_users (
  subject text primary key,
  last_seen timestamptz not null default now()
);

create table demo_active_requests (
  id uuid primary key,
  subject text not null references demo_active_users(subject) on delete cascade,
  backend_pid integer not null,
  lock_key integer not null,
  is_question boolean not null
);
create index demo_active_requests_subject_idx on demo_active_requests(subject);

create table demo_question_rates (
  subject text primary key,
  window_start timestamptz not null,
  request_count integer not null
);
