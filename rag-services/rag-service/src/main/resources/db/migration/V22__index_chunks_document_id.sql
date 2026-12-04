-- Speeds up per-document chunk deletes, size updates, and the stale-embedding scan join.
create index if not exists chunks_document_id_idx on chunks (document_id);
