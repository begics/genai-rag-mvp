-- The operator's kill switch: one row with the current operating mode. NORMAL serves everything; WARN shows a banner;
-- READ_ONLY refuses uploads, imports, catalog searches and indexing actions; SUSPENDED also refuses questions and
-- pauses indexing, so no model or outside call is made. Changes go through /api/ops/operating-mode and the audit trail.
create table operating_mode (
  id smallint primary key check (id = 1),
  mode varchar(16) not null check (mode in ('NORMAL', 'WARN', 'READ_ONLY', 'SUSPENDED')),
  reason varchar(500),
  changed_by varchar(200),
  changed_at timestamptz not null default now()
);

insert into operating_mode(id, mode) values (1, 'NORMAL');
