alter table indexing_jobs add column chunks_ref varchar(1000);

alter table indexing_jobs drop constraint indexing_jobs_payload_check;
alter table indexing_jobs
  add constraint indexing_jobs_payload_check check (
    (
      status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT')
      and (
        (job_type = 'INDEX'
         and (object_key is not null or content is not null or content_ref is not null or chunks_ref is not null)
         and (not review_required or screened_at is null or reviewed_at is not null))
        or (job_type = 'REEMBED' and object_key is null and content is null
            and content_ref is null and chunks_ref is null)
      )
    )
    or (
      status = 'AWAITING_APPROVAL' and job_type = 'INDEX' and review_required
      and object_key is null and (content is not null or content_ref is not null)
      and chunks_ref is null and screened_at is not null and reviewed_at is null
    )
    or (
      status = 'COMPLETED' and object_key is null and content is null
      and content_ref is null and chunks_ref is null
      and (job_type = 'REEMBED' or not review_required or (screened_at is not null and reviewed_at is not null))
    )
    or (
      status in ('FAILED', 'DEAD_LETTER', 'REJECTED')
      and object_key is null and content is null and content_ref is null and chunks_ref is null
    )
  );
