-- The embedding model in use had no price row, so its calls were recorded without a cost (checked 2026-12-24 on
-- the provider's public price page).
insert into provider_usage_prices
    (id, operation, model, currency, input_per_million, output_per_million, effective_from, source)
values
    ('infomaniak-2026-12-24-qwen3-embedding', 'embeddings', 'Qwen/Qwen3-Embedding-8B',
     'CHF', 0.07, 0, '2026-12-24',
     'https://www.infomaniak.com/en/hosting/ai-services/prices');
