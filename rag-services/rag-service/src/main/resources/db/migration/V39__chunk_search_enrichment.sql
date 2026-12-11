alter table chunks add column search_content text;

drop index if exists chunks_search_vector_idx;
alter table chunks drop column search_vector;
alter table chunks
  add column search_vector tsvector
  generated always as (
    to_tsvector('simple', content || case
      when search_content is null or btrim(search_content) = '' then ''
      else E'\n\n' || search_content
    end)
  ) stored;

create index chunks_search_vector_idx on chunks using gin (search_vector);

update chunks
   set size_bytes = coalesce(pg_column_size(content), 0)
                  + coalesce(pg_column_size(search_content), 0)
                  + coalesce(pg_column_size(embedding), 0)
                  + coalesce(pg_column_size(search_vector), 0);
