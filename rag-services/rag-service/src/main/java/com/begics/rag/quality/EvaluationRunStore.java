package com.begics.rag.quality;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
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
    requireUpdate(jdbc.update("""
        update evaluation_runs
           set status='COLLECTING', started_at=now(), total_cases=?, git_sha=?, dataset_sha256=?,
               events = events || ?::jsonb
         where id=? and status='QUEUED'
        """, totalCases, gitSha, datasetSha256,
        "[{\"message\":\"Dataset validation and collection started.\"}]", id));
  }

  public void scoring(UUID id, String answerModel) {
    requireUpdate(jdbc.update("""
        update evaluation_runs
           set status='SCORING', answer_model=?, events=events || ?::jsonb
         where id=? and status='COLLECTING'
        """, answerModel, "[{\"message\":\"Scoring started.\"}]", id));
  }

  public void complete(UUID id, JsonNode report, String evaluatorModel) {
    requireUpdate(jdbc.update("""
        update evaluation_runs
           set status='COMPLETED', finished_at=now(), report=?::jsonb, evaluator_model=?,
               events=events || ?::jsonb
         where id=? and status='SCORING'
        """, serialize(report), evaluatorModel,
        "[{\"message\":\"Evaluation completed.\"}]", id));
  }

  public void fail(UUID id, Throwable failure) {
    jdbc.update("""
        update evaluation_runs
           set status='FAILED', finished_at=now(), error_type=?,
               events=events || ?::jsonb
         where id=? and status in ('QUEUED','COLLECTING','SCORING')
        """, failure.getClass().getSimpleName(),
        serialize(json.createArrayNode().addObject().put(
            "message", "Evaluation failed: " + failure.getClass().getSimpleName())), id);
  }

  private static void requireUpdate(int updated) {
    if (updated != 1) throw new IllegalStateException("Evaluation is no longer active");
  }

  public void heartbeat(UUID id) {
    requireUpdate(jdbc.update("""
        update evaluation_runs set heartbeat_at=now()
         where id=? and status in ('QUEUED','COLLECTING','SCORING')
        """, id));
  }

  public void rememberScoringJob(UUID id, UUID workspace, UUID job) {
    requireUpdate(jdbc.update("""
        update evaluation_runs set scoring_job_id=?, scoring_workspace_id=?
         where id=? and status='SCORING'
        """, job, workspace, id));
  }

  public int expireInterrupted() {
    return jdbc.update("""
        update evaluation_runs set status='FAILED', finished_at=now(), error_type='InterruptedRun',
          events=events || '[{"message":"Worker heartbeat expired. No paid work was replayed."}]'::jsonb
         where status in ('QUEUED','COLLECTING','SCORING')
           and heartbeat_at < now() - interval '5 minutes'
        """);
  }

  @Transactional
  public UUID createTemporaryWorkspace(UUID run, String subject, java.util.function.Supplier<UUID> create) {
    UUID workspace = create.get();
    requireUpdate(jdbc.update("""
        insert into evaluation_workspaces(workspace_id, run_id, owner_subject)
        select ?, id, owner_subject from evaluation_runs
         where id=? and owner_subject=? and status='COLLECTING'
        """, workspace, run, subject));
    return workspace;
  }

  public record PendingWorkspace(UUID id, String subject) {}

  public List<PendingWorkspace> claimCleanup() {
    return jdbc.query("""
        update evaluation_workspaces set retry_at=now()+interval '5 minutes'
         where workspace_id in (
           select w.workspace_id from evaluation_workspaces w
           where w.retry_at <= now() and not exists (
             select 1 from evaluation_runs r where r.id=w.run_id
               and r.status in ('QUEUED','COLLECTING','SCORING'))
           order by w.retry_at limit 10 for update skip locked)
        returning workspace_id, owner_subject
        """, (rs, row) -> new PendingWorkspace(rs.getObject(1, UUID.class), rs.getString(2)));
  }

  public List<String> uploads(UUID workspace) {
    return jdbc.queryForList("select object_key from uploaded_objects where workspace_id=?",
        String.class, workspace);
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

  /**
   * Deletes a workspace. For a temporary evaluation workspace (registered in {@code evaluation_workspaces}) its
   * indexing jobs and documents are deleted in the same statement first: their foreign keys deliberately do not
   * cascade, to protect real workspaces, and would otherwise block the cleanup for ever.
   */
  public void deleteWorkspace(UUID workspaceId) {
    jdbc.update("""
        with evaluation as (select workspace_id from evaluation_workspaces where workspace_id = ?),
             jobs as (delete from indexing_jobs where workspace_id in (select workspace_id from evaluation) returning 1),
             docs as (delete from documents where workspace_id in (select workspace_id from evaluation) returning 1)
        delete from workspaces where id = ?
        """, workspaceId, workspaceId);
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
