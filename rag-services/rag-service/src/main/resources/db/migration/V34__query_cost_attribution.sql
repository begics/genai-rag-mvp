-- Ties each provider call to the query that caused it, so the Ops page can report cost per query.
alter table provider_usage_calls add column query_id uuid;
create index provider_usage_calls_query on provider_usage_calls(query_id) where query_id is not null;
alter table ops_query_measurements add column query_id uuid;
create index ops_query_measurements_query on ops_query_measurements(query_id) where query_id is not null;
