alter table indexing_jobs add column traceparent varchar(55);

alter table indexing_jobs
  add constraint indexing_jobs_traceparent_check
  check (
    traceparent is null
    or (
      traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$'
      and substring(traceparent from 4 for 32) <> repeat('0', 32)
      and substring(traceparent from 37 for 16) <> repeat('0', 16)
    )
  );
