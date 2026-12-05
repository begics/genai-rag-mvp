package com.begics.rag.store;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OpsIncidentStore {
  private final JdbcTemplate jdbc;

  public OpsIncidentStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public List<Signal> signals(UUID workspace, int days) {
    return jdbc.query("""
        select * from (
          select 'FEEDBACK' as type, f.id, f.created_at, f.question as description,
                 f.diagnostic_id, c.failure_mode, null::text as failure_stage,
                 null::bigint as failure_stage_duration_ms
            from answer_feedback f
            left join feedback_classifications c on c.feedback_id = f.id and c.workspace_id = f.workspace_id
           where f.workspace_id = ? and not f.helpful and f.created_at >= now() - (? * interval '1 day')
             and not exists (select 1 from ops_incidents i where i.workspace_id = f.workspace_id
                             and i.signal_type = 'FEEDBACK' and i.signal_id = f.id)
          union all
          select 'QUERY_FAILURE', q.id, q.completed_at, 'Query execution failed', d.id, null,
                 q.failure_stage, q.failure_stage_duration_ms
            from ops_query_measurements q
            left join query_diagnostics d on d.id = q.diagnostic_id and d.workspace_id = q.workspace_id
              and d.created_at >= now() - interval '7 days'
           where q.workspace_id = ? and not q.succeeded and q.completed_at >= now() - (? * interval '1 day')
             and not exists (select 1 from ops_incidents i where i.workspace_id = q.workspace_id
                             and i.signal_type = 'QUERY_FAILURE' and i.signal_id = q.id)
        ) signals order by created_at desc limit 100
        """, (rs, row) -> new Signal(rs.getString("type"), rs.getLong("id"),
        rs.getTimestamp("created_at").toInstant(), rs.getString("description"),
        rs.getObject("diagnostic_id", UUID.class), rs.getString("failure_mode"),
        rs.getString("failure_stage"), rs.getObject("failure_stage_duration_ms", Long.class)),
        workspace, days, workspace, days);
  }

  public boolean signalExists(UUID workspace, String type, long id) {
    String sql = switch (type) {
      case "FEEDBACK" -> "select count(*) from answer_feedback where workspace_id = ? and id = ? and not helpful";
      case "QUERY_FAILURE" -> "select count(*) from ops_query_measurements where workspace_id = ? and id = ? and not succeeded";
      default -> throw new IllegalArgumentException("Invalid signal type");
    };
    return jdbc.queryForObject(sql, Long.class, workspace, id) > 0;
  }

  public List<Incident> list(UUID workspace) {
    return jdbc.query("""
        select id, signal_type, signal_id, stage, symptom, cause, action, verification,
               follow_up, status, created_by, created_at, updated_at
          from ops_incidents where workspace_id = ?
         order by case when status = 'OPEN' then 0 else 1 end, updated_at desc limit 100
        """, (rs, row) -> new Incident(rs.getObject("id", UUID.class), rs.getString("signal_type"),
        rs.getObject("signal_id", Long.class), rs.getString("stage"), rs.getString("symptom"),
        rs.getString("cause"), rs.getString("action"), rs.getString("verification"),
        rs.getString("follow_up"), rs.getString("status"), rs.getString("created_by"),
        rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()), workspace);
  }

  public void create(UUID workspace, UUID id, String subject, Note note) {
    jdbc.update("""
        insert into ops_incidents(id, workspace_id, signal_type, signal_id, stage, symptom, cause,
                                  action, verification, follow_up, status, created_by)
        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """, id, workspace, note.signalType(), note.signalId(), note.stage(), note.symptom(), note.cause(),
        note.action(), note.verification(), note.followUp(), note.status(), subject);
  }

  public int update(UUID workspace, UUID id, Note note) {
    return jdbc.update("""
        update ops_incidents set stage = ?, symptom = ?, cause = ?, action = ?, verification = ?,
               follow_up = ?, status = ?, updated_at = now()
         where workspace_id = ? and id = ?
        """, note.stage(), note.symptom(), note.cause(), note.action(), note.verification(),
        note.followUp(), note.status(), workspace, id);
  }

  public record Signal(String type, long id, Instant createdAt, String description, UUID diagnosticId,
                       String failureMode, String failureStage, Long failureStageDurationMs) {}
  public record Note(String signalType, Long signalId, String stage, String symptom, String cause,
                     String action, String verification, String followUp, String status) {}
  public record Incident(UUID id, String signalType, Long signalId, String stage, String symptom,
                         String cause, String action, String verification, String followUp, String status,
                         String createdBy, Instant createdAt, Instant updatedAt) {}
}
