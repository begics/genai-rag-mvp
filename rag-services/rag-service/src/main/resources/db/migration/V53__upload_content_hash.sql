-- The SHA-256 of each uploaded file's bytes, so the same file uploaded again into a workspace (under any name) is
-- recognised and not stored, screened and indexed a second time. Older uploads have no hash and are never matched.
alter table uploaded_objects add column content_sha256 char(64);

create index uploaded_objects_content_idx on uploaded_objects (workspace_id, content_sha256)
  where content_sha256 is not null;
