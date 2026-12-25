-- One row per UTC month in which the spend guard suspended the service, so it acts once a month and an
-- administrator who switches back stays in charge.
create table spend_guard_suspensions (
    month date primary key,
    suspended_at timestamptz not null default now(),
    known_spend numeric(14, 6) not null,
    spend_limit numeric(14, 6) not null
);
