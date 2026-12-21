-- The search filter matches a document by its full source or by the last path segment. Computing that segment per
-- row in the query prevented any index use; store it once so the filter compares a plain indexed column.
alter table documents
  add column source_name text
  generated always as (regexp_replace(source, '^.*/', '')) stored;

create index documents_workspace_source_name_idx on documents (workspace_id, source_name);
