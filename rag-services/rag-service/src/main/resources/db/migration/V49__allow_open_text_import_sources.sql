-- Texts imported from catalog search (Gutenberg books, Internet Archive texts, clinical studies, drug labels and EU
-- acts) are recorded like imported papers, so a repeat import reuses the first one.
alter table scholarly_sources drop constraint scholarly_sources_source_type_check;
alter table scholarly_sources add constraint scholarly_sources_source_type_check check (source_type in
  ('ARXIV', 'UNPAYWALL_OA', 'GUTENBERG', 'INTERNET_ARCHIVE', 'CLINICAL_TRIALS', 'OPENFDA', 'EUR_LEX'));
