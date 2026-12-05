alter table provider_usage_calls add column user_subject text;
create index provider_usage_calls_user_started on provider_usage_calls(user_subject, started_at)
  where user_subject is not null;
alter table indexing_jobs add column budget_user_subject text;

create table user_api_budgets (
  user_subject text primary key,
  monthly_chf numeric(16, 2) not null check (monthly_chf > 0),
  updated_at timestamptz not null default now(),
  updated_by text not null
);

create table user_api_budget_requests (
  id uuid primary key,
  user_subject text not null,
  requested_chf numeric(16, 2) not null check (requested_chf > 0),
  status text not null check (status in ('PENDING', 'APPROVED', 'REJECTED')),
  created_at timestamptz not null default now(),
  decided_at timestamptz,
  decided_by text
);
create unique index user_api_budget_requests_one_pending
  on user_api_budget_requests(user_subject) where status = 'PENDING';
