alter table documents
  add column extracted_characters bigint,
  add column extracted_letters bigint,
  add column extracted_words bigint,
  add column physical_pages integer check (physical_pages > 0),
  add column slide_count integer check (slide_count > 0),
  add column detected_pictures integer check (detected_pictures >= 0),
  add column detected_tables integer check (detected_tables >= 0),
  add constraint document_text_statistics_nonnegative check (
    num_nonnulls(extracted_characters, extracted_letters, extracted_words) = 0
    or (num_nonnulls(extracted_characters, extracted_letters, extracted_words) = 3
        and extracted_characters >= 0 and extracted_letters >= 0 and extracted_words >= 0
        and extracted_letters <= extracted_characters and extracted_words <= extracted_characters)
  );

alter table indexing_jobs
  add column extracted_physical_pages integer check (extracted_physical_pages > 0),
  add column extracted_slide_count integer check (extracted_slide_count > 0),
  add column extracted_detected_pictures integer check (extracted_detected_pictures >= 0),
  add column extracted_detected_tables integer check (extracted_detected_tables >= 0),
  add column extracted_page_spans jsonb,
  add column extracted_page_text_hash text;

alter table chunks
  add column page_number integer check (page_number > 0);
