alter table ops_query_measurements
  add column failure_stage text,
  add column failure_stage_duration_ms bigint,
  add constraint ops_failure_stage_valid check (
    (failure_stage is null and failure_stage_duration_ms is null)
    or (not succeeded and failure_stage is not null and failure_stage in ('plan', 'search', 'rerank')
        and failure_stage_duration_ms is not null and failure_stage_duration_ms >= 0)
  );
