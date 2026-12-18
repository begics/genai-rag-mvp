-- Live progress of the step a job is running: how many parts are done of how many, and when the step started.
-- Both counts are set together or not at all; the clock restarts only when the step changes.
alter table indexing_jobs
  add column progress_done integer,
  add column progress_total integer,
  add column stage_started_at timestamptz,
  add constraint indexing_jobs_progress_check check (
    (progress_done is null and progress_total is null)
    or (progress_total > 0 and progress_done between 0 and progress_total));
