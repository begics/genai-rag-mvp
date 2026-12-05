package com.begics.rag.store;

import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.ProviderUsageReport;
import com.begics.rag.observability.UsageContext;
import com.begics.rag.observability.BudgetUserContext;
import com.begics.rag.observability.QueryDiagnosticContext;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ProviderUsageStore implements ProviderUsageRecorder {
  private final JdbcTemplate jdbc;

  public ProviderUsageStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public UUID start(String operation, String model, boolean retriesVisible) {
    UUID id = UUID.randomUUID();
    UsageContext context = UsageContext.current();
    jdbc.update("""
        insert into provider_usage_calls
          (id, run_id, suite, user_subject, query_id, operation, model, outcome, price_id, input_per_million,
           output_per_million, currency, retry_visibility)
        select ?, ?, ?, ?, ?, ?, ?, 'started', p.id, p.input_per_million, p.output_per_million,
               p.currency, ?
          from (select 1) seed
          left join lateral (
            select * from provider_usage_prices
             where operation = ? and model = ? and effective_from <= current_date
             order by effective_from desc limit 1
          ) p on true
        """, id, context == null ? null : context.runId(), context == null ? null : context.suite(),
        BudgetUserContext.current(), QueryDiagnosticContext.currentQueryId(), operation, model, retriesVisible ? "single" : "unknown", operation, model);
    return id;
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void finish(UUID id, boolean success, Long inputTokens, Long outputTokens, Long httpClientInvocations) {
    int updated = jdbc.update("""
        update provider_usage_calls
           set finished_at = now(), outcome = ?, input_tokens = ?, output_tokens = ?, http_client_invocations = ?,
               estimated_cost = case
                 when input_per_million is not null and ?::bigint is not null and ?::bigint is not null
                 then (?::numeric * input_per_million + ?::numeric * output_per_million) / 1000000
                 else null end
         where id = ? and outcome = 'started'
        """, success ? "success" : "failed", inputTokens, outputTokens, httpClientInvocations,
        inputTokens, outputTokens, inputTokens, outputTokens, id);
    if (updated != 1) {
      throw new IllegalStateException("Provider usage call could not be completed");
    }
  }

  public ProviderUsageReport report(UUID runId, String suite, int limit, int offset) {
    String filter = " where (?::uuid is null or run_id = ?) and (?::text is null or suite = ?) ";
    ProviderUsageReport.Totals totals = jdbc.queryForObject("""
        select count(*) as calls, count(*) filter (where outcome = 'started') as in_flight,
               count(*) filter (where outcome = 'failed') as failed,
               count(*) filter (where input_tokens is null or output_tokens is null) as unknown_usage,
               count(*) filter (where estimated_cost is null) as unknown_cost,
               count(*) filter (where retry_visibility = 'unknown') as unknown_retries,
               sum(input_tokens)::bigint as input_tokens, sum(output_tokens)::bigint as output_tokens,
               sum(estimated_cost) as estimated_chf,
               sum(http_client_invocations)::bigint as http_client_invocations,
               count(*) filter (where http_client_invocations is null) as unknown_http_client_invocations
          from provider_usage_calls
        """ + filter, (rs, row) -> new ProviderUsageReport.Totals(rs.getLong("calls"), rs.getLong("in_flight"),
        rs.getLong("failed"), rs.getLong("unknown_usage"), rs.getLong("unknown_cost"),
        rs.getLong("unknown_retries"), rs.getObject("input_tokens", Long.class),
        rs.getObject("output_tokens", Long.class), rs.getBigDecimal("estimated_chf"),
        rs.getObject("http_client_invocations", Long.class), rs.getLong("unknown_http_client_invocations")),
        runId, runId, suite, suite);
    long unfinishedJobs = jdbc.queryForObject("""
        select count(*) from indexing_jobs
         where usage_run_id is not null
           and (?::uuid is null or usage_run_id = ?)
           and (?::text is null or usage_suite = ?)
           and status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT', 'AWAITING_APPROVAL')
        """, Long.class, runId, runId, suite, suite);
    List<ProviderUsageReport.Entry> calls = jdbc.query("""
        select id, run_id, suite, operation, model, started_at, finished_at, outcome,
               input_tokens, output_tokens, price_id, currency, estimated_cost, retry_visibility, http_client_invocations
          from provider_usage_calls
        """ + filter + " order by started_at, id limit ? offset ?",
        (rs, row) -> new ProviderUsageReport.Entry(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
            rs.getString("suite"), rs.getString("operation"), rs.getString("model"),
            rs.getTimestamp("started_at").toInstant(),
            rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
            rs.getString("outcome"), rs.getObject("input_tokens", Long.class),
            rs.getObject("output_tokens", Long.class), rs.getString("price_id"), rs.getString("currency"),
            rs.getBigDecimal("estimated_cost"), rs.getString("retry_visibility"),
            rs.getObject("http_client_invocations", Long.class)),
        runId, runId, suite, suite, limit, offset);
    return new ProviderUsageReport(runId, suite, totals, unfinishedJobs, calls, limit, offset);
  }
}
