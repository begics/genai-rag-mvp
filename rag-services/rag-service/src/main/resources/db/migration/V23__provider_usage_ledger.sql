create table provider_usage_prices (
  id text primary key,
  operation text not null,
  model text not null,
  currency text not null check (currency = 'CHF'),
  input_per_million numeric(16, 8) not null check (input_per_million >= 0),
  output_per_million numeric(16, 8) not null check (output_per_million >= 0),
  effective_from date not null,
  source text not null,
  unique (operation, model, effective_from)
);

insert into provider_usage_prices
    (id, operation, model, currency, input_per_million, output_per_million, effective_from, source)
values
    ('infomaniak-2026-12-04-gemma4', 'chat', 'google/gemma-4-31B-it', 'CHF', 0.20, 0.40,
     '2026-12-04', 'https://www.infomaniak.com/en/hosting/ai-services/prices'),
    ('infomaniak-2026-12-04-bge-embedding', 'embeddings', 'bge_multilingual_gemma2', 'CHF', 0.065, 0,
     '2026-12-04', 'https://www.infomaniak.com/en/hosting/ai-services/prices'),
    ('infomaniak-2026-12-04-bge-reranker', 'rerank', 'BAAI/bge-reranker-v2-m3', 'CHF', 0.01, 0,
     '2026-12-04', 'https://www.infomaniak.com/en/hosting/ai-services/prices');

create table provider_usage_calls (
  id uuid primary key,
  run_id uuid,
  suite varchar(64),
  operation text not null,
  model text not null,
  started_at timestamptz not null default now(),
  finished_at timestamptz,
  outcome text not null check (outcome in ('started', 'success', 'failed')),
  input_tokens bigint check (input_tokens >= 0),
  output_tokens bigint check (output_tokens >= 0),
  price_id text references provider_usage_prices(id),
  input_per_million numeric(16, 8),
  output_per_million numeric(16, 8),
  currency text,
  estimated_cost numeric(24, 12),
  retry_visibility text not null check (retry_visibility in ('single', 'unknown')),
  check ((run_id is null and suite is null) or (run_id is not null and suite is not null))
);

create index provider_usage_calls_run on provider_usage_calls(run_id, suite, started_at);
alter table indexing_jobs add column usage_run_id uuid;
alter table indexing_jobs add column usage_suite varchar(64);
alter table indexing_jobs add constraint indexing_jobs_usage_context_check
  check ((usage_run_id is null and usage_suite is null)
      or (usage_run_id is not null and usage_suite is not null));
create index indexing_jobs_usage_run on indexing_jobs(usage_run_id, usage_suite)
  where usage_run_id is not null;
