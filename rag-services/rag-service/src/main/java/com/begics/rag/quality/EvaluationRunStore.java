package com.begics.rag.quality;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class EvaluationRunStore {
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public EvaluationRunStore(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public RunSummary create(UUID workspaceId, String subject, String dataset,
                           EvaluationDatasetCatalog.Mode mode) {
    UUID id = UUID.randomUUID();
    jdbc.update("""
        insert into evaluation_runs(id, workspace_id, owner_subject, dataset, mode, status, events)
        values (?, ?, ?, ?, ?, 'QUEUED', ?::jsonb)
        """, id, workspaceId, subject, dataset, mode.name(),
        "[{\"message\":\"Evaluation queued.\"}]");
    return get(workspaceId, id);
  }

  public void start(UUID id, int totalCases, String gitSha, String datasetSha256) {
    jdbc.update("""
        update evaluation_runs
           set status='COLLECTING', started_at=now(), total_cases=?, git_sha=?, dataset_sha256=?,
               events = events || ?::jsonb
         where id=?
        """, totalCases, gitSha, datasetSha256,
        "[{\"message\":\"Dataset validation and collection started.\"}]", id);
  }

  public void scoring(UUID id, String answerModel) {
    jdbc.update("""
        update evaluation_runs
           set status='SCORING', answer_model=?, events=events || ?::jsonb
         where id=?
        """, answerModel, "[{\"message\":\"RAGAS scoring started.\"}]", id);
  }

  public void complete(UUID id, JsonNode report, String evaluatorModel) {
    jdbc.update("""
        update evaluation_runs
           set status='COMPLETED', finished_at=now(), report=?::jsonb, evaluator_model=?,
               events=events || ?::jsonb
         where id=?
        """, serialize(report), evaluatorModel,
        "[{\"message\":\"Evaluation completed.\"}]", id);
  }

  public void fail(UUID id, Throwable failure) {
    jdbc.update("""
        update evaluation_runs
           set status='FAILED', finished_at=now(), error_type=?,
               events=events || ?::jsonb
         where id=?
        """, failure.getClass().getSimpleName(),
        serialize(json.createArrayNode().addObject().put(
            "message", "Evaluation failed: " + failure.getClass().getSimpleName())), id);
  }

  public void addRecord(UUID runId, String dataset, String caseId, String mode,
                        Boolean passed, JsonNode record, JsonNode detail) {
    jdbc.update("""
        insert into evaluation_run_records(run_id, dataset, case_id, mode, passed, record, detail)
        values (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)
        on conflict (run_id, dataset, case_id) do update
          set passed=excluded.passed, record=excluded.record, detail=excluded.detail
        """, runId, dataset, caseId, mode, passed, serialize(record), serialize(detail));
    jdbc.update("""
        update evaluation_runs
           set completed_cases=(select count(*) from evaluation_run_records where run_id=?)
         where id=?
        """, runId, runId);
  }

  public List<JsonNode> records(UUID runId) {
    return jdbc.query("""
        select record::text from evaluation_run_records
         where run_id=? order by id
        """, (rs, row) -> parse(rs.getString(1)), runId);
  }

  public void deleteWorkspace(UUID workspaceId) {
    jdbc.update("delete from workspaces where id=?", workspaceId);
  }

  public List<RunSummary> list(UUID workspaceId) {
    return jdbc.query("""
        select * from evaluation_runs where workspace_id=?
         order by created_at desc limit 50
        """, this::run, workspaceId);
  }

  public RunSummary get(UUID workspaceId, UUID id) {
    return jdbc.query("""
        select * from evaluation_runs where workspace_id=? and id=?
        """, this::run, workspaceId, id).stream().findFirst()
        .orElseThrow(() -> new java.util.NoSuchElementException("Evaluation run not found"));
  }

  private RunSummary run(ResultSet rs, int row) throws SQLException {
    return new RunSummary(
        rs.getObject("id", UUID.class),
        rs.getObject("workspace_id", UUID.class),
        rs.getString("dataset"),
        EvaluationDatasetCatalog.Mode.valueOf(rs.getString("mode")),
        rs.getString("status"),
        instant(rs.getTimestamp("created_at")),
        instant(rs.getTimestamp("started_at")),
        instant(rs.getTimestamp("finished_at")),
        rs.getInt("total_cases"),
        rs.getInt("completed_cases"),
        parse(rs.getString("report")),
        rs.getString("error_type"),
        parse(rs.getString("events")),
        rs.getString("git_sha"),
        rs.getString("dataset_sha256"),
        rs.getString("answer_model"),
        rs.getString("evaluator_model"));
  }

  // The PostgreSQL driver does not convert timestamptz to Instant directly.
  private static Instant instant(Timestamp value) {
    return value == null ? null : value.toInstant();
  }

  private String serialize(JsonNode value) {
    return value == null ? "null" : json.writeValueAsString(value);
  }

  private JsonNode parse(String value) {
    if (value == null) return null;
    return json.readTree(value);
  }

  public record RunSummary(
      UUID id, UUID workspaceId, String dataset, EvaluationDatasetCatalog.Mode mode, String status,
      Instant createdAt, Instant startedAt, Instant finishedAt, int totalCases, int completedCases,
      JsonNode report, String errorType, JsonNode events, String gitSha, String datasetSha256,
      String answerModel, String evaluatorModel) {}
}
