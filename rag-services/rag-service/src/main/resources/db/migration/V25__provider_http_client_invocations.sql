alter table provider_usage_calls
  add column http_client_invocations bigint check (http_client_invocations >= 0);
