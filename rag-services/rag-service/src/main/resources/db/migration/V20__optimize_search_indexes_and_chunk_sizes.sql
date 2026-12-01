alter table chunks add column if not exists size_bytes bigint not null default 0;

update chunks
   set size_bytes = coalesce(pg_column_size(content), 0)
                  + coalesce(pg_column_size(embedding), 0)
                  + coalesce(pg_column_size(search_vector), 0);

create index if not exists documents_workspace_source_idx on documents (workspace_id, source);
create index if not exists workspace_members_subject_role_idx on workspace_members (subject, role, workspace_id);
