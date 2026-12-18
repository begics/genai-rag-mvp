-- Where an imported paper came from. One row per paper and workspace: the row is written as a claim before the
-- download (object_key null), so a second import of the same paper waits for or reuses the first instead of
-- downloading it again. Deleting the file deletes its provenance, so the paper can be imported again.
create table scholarly_sources (
  workspace_id uuid not null references workspaces(id) on delete cascade,
  source_type varchar(20) not null check (source_type in ('ARXIV', 'UNPAYWALL_OA')),
  external_id varchar(300) not null,
  object_key varchar(1000) references uploaded_objects(object_key) on delete cascade,
  imported_by varchar(200) not null,
  title text,
  authors text,
  published_year integer check (published_year between 1000 and 9999),
  license varchar(500),
  canonical_url varchar(2000),
  filename varchar(255),
  size_bytes bigint check (size_bytes >= 0),
  -- Identifies the request that holds the claim, so a request whose claim went stale and was taken over can no
  -- longer complete or release it.
  claim_token uuid not null,
  claimed_at timestamptz not null default now(),
  imported_at timestamptz,
  primary key (workspace_id, source_type, external_id),
  check ((object_key is null) = (imported_at is null))
);

create unique index scholarly_sources_object_key_idx on scholarly_sources (object_key) where object_key is not null;
