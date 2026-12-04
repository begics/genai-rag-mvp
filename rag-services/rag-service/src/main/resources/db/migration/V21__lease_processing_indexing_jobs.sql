alter table indexing_jobs add column lease_expires_at timestamptz;

create index indexing_jobs_processing_lease_idx on indexing_jobs (lease_expires_at)
  where status = 'PROCESSING';
