alter table indexing_jobs drop constraint indexing_jobs_stage_check;
alter table indexing_jobs add constraint indexing_jobs_stage_check check (
  (status = 'QUEUED' and stage = 'QUEUED')
  or (status = 'PROCESSING' and stage in (
    'READING', 'SCANNING', 'TRANSCRIBING', 'OCR', 'VISUAL_ANALYSIS', 'ORIGINAL_REVIEW',
    'SCREENING', 'CHUNKING', 'EMBEDDING', 'SAVING', 'REINDEXING'
  ))
  or (status = 'RETRY_WAIT' and stage = 'RETRY_WAIT')
  or (status = 'AWAITING_APPROVAL' and stage = 'REVIEW_PENDING')
  or (status = 'COMPLETED' and stage = 'COMPLETED')
  or (status = 'FAILED' and stage in (
    'FAILED', 'READING', 'SCANNING', 'TRANSCRIBING', 'OCR', 'VISUAL_ANALYSIS', 'ORIGINAL_REVIEW',
    'SCREENING', 'CHUNKING', 'EMBEDDING', 'SAVING', 'REINDEXING'
  ))
  or (status = 'DEAD_LETTER' and stage = 'DEAD_LETTER')
  or (status = 'REJECTED' and stage = 'REJECTED')
  or (status = 'CANCELLED' and stage = 'CANCELLED')
);
