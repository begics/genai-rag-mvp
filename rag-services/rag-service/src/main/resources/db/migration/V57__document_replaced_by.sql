-- A document can be marked as replaced by a newer version; replaced documents are left out of search. Deleting the
-- newer version makes the older one current again.
alter table documents add column replaced_by uuid references documents(id) on delete set null;
create index documents_replaced_by_idx on documents (replaced_by) where replaced_by is not null;
