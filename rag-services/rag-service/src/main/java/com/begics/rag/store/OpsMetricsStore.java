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
    jdbc.update("""
        insert into ops_query_measurements(workspace_id, duration_ms, succeeded, diagnostic_id,
                                           failure_stage, failure_stage_duration_ms)
        values (?, ?, ?, ?, ?, ?)
        """, workspaceId, durationMs, succeeded, diagnosticId, failureStage, failureStageDurationMs);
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

  public int deleteExpired() {
    return jdbc.update("delete from ops_query_measurements where completed_at < now() - interval '90 days'");
  }

  public record FeedbackCounts(long total, long helpful) {}
  public record QueryCounts(long total, long completed, Double medianMs, Double p95Ms) {}
}
