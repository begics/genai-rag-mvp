-- Texts imported from Fedlex (Swiss federal law, free of copyright under Art. 5 URG) are recorded like other open-text
-- imports, so a repeat import reuses the first one.
alter table scholarly_sources drop constraint scholarly_sources_source_type_check;
alter table scholarly_sources add constraint scholarly_sources_source_type_check check (source_type in
  ('ARXIV', 'UNPAYWALL_OA', 'GUTENBERG', 'INTERNET_ARCHIVE', 'CLINICAL_TRIALS', 'OPENFDA', 'EUR_LEX', 'FEDLEX'));
