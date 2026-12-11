package com.begics.rag.store;

import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OpsMetricsStore {
  private final JdbcTemplate jdbc;

  public OpsMetricsStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public FeedbackCounts feedback(UUID workspaceId, Instant from, Instant until) {
    return jdbc.queryForObject("""
        select count(*) as total, count(*) filter (where helpful) as helpful
          from answer_feedback
         where workspace_id = ? and created_at >= ? and created_at < ?
        """, (rs, row) -> new FeedbackCounts(rs.getLong("total"), rs.getLong("helpful")),
        workspaceId, java.sql.Timestamp.from(from), java.sql.Timestamp.from(until));
  }

  public void record(UUID workspaceId, long durationMs, boolean succeeded) {
    record(workspaceId, durationMs, succeeded, null);
  }

  public void record(UUID workspaceId, long durationMs, boolean succeeded, UUID diagnosticId) {
    record(workspaceId, durationMs, succeeded, diagnosticId, null, null);
  }

  public void record(UUID workspaceId, long durationMs, boolean succeeded, UUID diagnosticId,
      String failureStage, Long failureStageDurationMs) {
    record(workspaceId, durationMs, succeeded, diagnosticId, failureStage, failureStageDurationMs, null);
  }

  public void record(UUID workspaceId, long durationMs, boolean succeeded, UUID diagnosticId,
      String failureStage, Long failureStageDurationMs, UUID queryId) {
    jdbc.update("""
        insert into ops_query_measurements(workspace_id, duration_ms, succeeded, diagnostic_id,
                                           failure_stage, failure_stage_duration_ms, query_id)
        values (?, ?, ?, ?, ?, ?, ?)
        """, workspaceId, durationMs, succeeded, diagnosticId, failureStage, failureStageDurationMs, queryId);
  }

  /**
   * Estimated provider cost per query. A query counts as fully priced only when every provider call
   * it made succeeded, has a known price and token counts, and was sent exactly once (no hidden retries).
   * Queries recorded before cost attribution existed have no query ID and are left out.
   */
  public QueryCosts costs(UUID workspaceId, Instant from, Instant until) {
    return jdbc.queryForObject("""
        with per_query as (
          select m.query_id,
                 count(c.id) as calls,
                 coalesce(sum(c.estimated_cost), 0) as known_cost,
                 count(c.id) filter (where c.estimated_cost is null or c.outcome <> 'success'
                   or not (c.retry_visibility = 'single' or c.http_client_invocations = 1)) as unpriced_calls
            from ops_query_measurements m
            left join provider_usage_calls c on c.query_id = m.query_id
           where m.workspace_id = ? and m.completed_at >= ? and m.completed_at < ?
             and m.query_id is not null
           group by m.query_id
        )
        select count(*) as queries,
               count(*) filter (where unpriced_calls = 0) as priced_queries,
               coalesce(sum(calls), 0) as calls,
               coalesce(sum(unpriced_calls), 0) as unpriced_calls,
               percentile_cont(0.5) within group (order by known_cost)
                 filter (where unpriced_calls = 0) as median_chf,
               avg(known_cost) filter (where unpriced_calls = 0) as mean_chf,
               coalesce(sum(known_cost), 0) as known_total_chf
          from per_query
        """, (rs, row) -> new QueryCosts(rs.getLong("queries"), rs.getLong("priced_queries"),
            rs.getLong("calls"), rs.getLong("unpriced_calls"), rs.getBigDecimal("median_chf"),
            rs.getBigDecimal("mean_chf"), rs.getBigDecimal("known_total_chf")),
        workspaceId, java.sql.Timestamp.from(from), java.sql.Timestamp.from(until));
  }

  public QueryCounts queries(UUID workspaceId, Instant from, Instant until) {
    return jdbc.queryForObject("""
        select count(*) as total, count(*) filter (where succeeded) as completed,
               percentile_cont(0.5) within group (order by duration_ms)
                 filter (where succeeded) as median_ms,
               percentile_cont(0.95) within group (order by duration_ms)
                 filter (where succeeded) as p95_ms
          from ops_query_measurements
         where workspace_id = ? and completed_at >= ? and completed_at < ?
        """, (rs, row) -> new QueryCounts(rs.getLong("total"), rs.getLong("completed"),
        rs.getObject("median_ms", Double.class), rs.getObject("p95_ms", Double.class)),
        workspaceId, java.sql.Timestamp.from(from), java.sql.Timestamp.from(until));
  }

  public QualityCounts quality(UUID workspaceId, Instant from, Instant until) {
    return jdbc.queryForObject("""
        select count(*) as sample_size,
               avg(relevance_score)::double precision as relevance,
               avg(groundedness_score)::double precision as groundedness,
               avg(citation_support_score)::double precision as citation_support,
               coalesce(sum(input_tokens), 0) as input_tokens,
               coalesce(sum(output_tokens), 0) as output_tokens
          from rag_quality_evaluations
         where workspace_id = ? and status = 'COMPLETED' and evaluated_at >= ? and evaluated_at < ?
        """, (rs, row) -> new QualityCounts(rs.getLong("sample_size"),
            rs.getObject("relevance", Double.class), rs.getObject("groundedness", Double.class),
            rs.getObject("citation_support", Double.class), rs.getLong("input_tokens"),
            rs.getLong("output_tokens")),
        workspaceId, java.sql.Timestamp.from(from), java.sql.Timestamp.from(until));
  }

  public int deleteExpired() {
    return jdbc.update("delete from ops_query_measurements where completed_at < now() - interval '90 days'");
  }

  public record FeedbackCounts(long total, long helpful) {}
  public record QueryCosts(long queries, long pricedQueries, long calls, long unpricedCalls,
                           java.math.BigDecimal medianChf, java.math.BigDecimal meanChf,
                           java.math.BigDecimal knownTotalChf) {}
  public record QueryCounts(long total, long completed, Double medianMs, Double p95Ms) {}
  public record QualityCounts(long sampleSize, Double relevance, Double groundedness,
                              Double citationSupport, long inputTokens, long outputTokens) {}
}
