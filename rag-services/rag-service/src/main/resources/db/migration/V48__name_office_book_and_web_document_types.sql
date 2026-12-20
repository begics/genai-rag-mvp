-- Office files were stored as 'other', so the file-type filter on Ask could not find them. Name them, and the
-- new book, web page and JSON types, the same way the indexer now does.
update documents
   set document_type = case
     when lower(source) like '%.docx' then 'docx'
     when lower(source) like '%.xlsx' then 'xlsx'
     when lower(source) like '%.pptx' then 'pptx'
     when lower(source) like '%.epub' then 'epub'
     when lower(source) like '%.rtf' then 'rtf'
     when lower(source) like '%.html' or lower(source) like '%.htm' then 'html'
     when lower(source) like '%.json' then 'json'
     else document_type
   end
 where document_type = 'other';
