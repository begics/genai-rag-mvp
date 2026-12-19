package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class EvaluationRunStoreIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private JdbcTemplate jdbc;
  private EvaluationRunStore store;
  private UUID workspace;

  @BeforeEach
  void freshSchema() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    store = new EvaluationRunStore(jdbc, JSON);
    workspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'evaluation')", workspace);
  }

  @Test
  void expiresOnlyAbandonedRunsAndClaimsTheirWorkspacesOnce() {
    var run = store.create(workspace, "alice", "all", EvaluationDatasetCatalog.Mode.ALL);
    var active = store.create(workspace, "alice", "all", EvaluationDatasetCatalog.Mode.ALL);
    var datasets = java.util.List.of("a", "b").stream().map(id ->
        new EvaluationDatasetCatalog.LoadedDataset(id, EvaluationDatasetCatalog.Mode.GOLDEN,
            java.util.List.of(), java.util.List.of(), java.util.List.of(), id.repeat(64))).toList();
    store.start(run.id(), 2, "abc", EvaluationDatasetCatalog.runFingerprint(datasets));
    assertThat(store.get(workspace, run.id()).datasetSha256()).matches("[0-9a-f]{64}");
    UUID temp = UUID.randomUUID();
    jdbc.update("insert into workspaces(id,name) values (?, 'temp')", temp);
    store.createTemporaryWorkspace(run.id(), "alice", () -> temp);
    store.scoring(run.id(), "model");
    store.rememberScoringJob(run.id(), temp, UUID.randomUUID());
    jdbc.update("update evaluation_workspaces set retry_at=now()");
    assertThat(store.claimCleanup()).isEmpty();
    jdbc.update("update evaluation_runs set heartbeat_at=now()-interval '6 minutes'");
    store.heartbeat(active.id());
    assertThat(store.expireInterrupted()).isOne();
    assertThat(store.get(workspace, run.id()).status()).isEqualTo("FAILED");
    assertThat(store.get(workspace, active.id()).status()).isEqualTo("QUEUED");
    assertThatThrownBy(() -> store.complete(run.id(), JSON.createObjectNode(), null))
        .isInstanceOf(IllegalStateException.class);
    assertThat(store.claimCleanup()).containsExactly(new EvaluationRunStore.PendingWorkspace(temp, "alice"));
    assertThat(store.claimCleanup()).isEmpty();
  }

  @Test
  void followsARunThroughCollectionScoringAndCompletion() {
    var queued = store.create(workspace, "alice", "hslu", EvaluationDatasetCatalog.Mode.RAGAS);
    assertThat(queued.status()).isEqualTo("QUEUED");
    assertThat(queued.mode()).isEqualTo(EvaluationDatasetCatalog.Mode.RAGAS);
    assertThat(queued.events().get(0).path("message").asText()).isEqualTo("Evaluation queued.");
    assertThat(queued.report()).isNull();

    store.start(queued.id(), 2, "abc123", "a".repeat(64));
    store.addRecord(queued.id(), "hslu", "case-1", "RAGAS", null,
        JSON.createObjectNode().put("user_input", "q1"), JSON.createObjectNode().put("prepared", true));
    store.addRecord(queued.id(), "hslu", "case-2", "GOLDEN", true,
        JSON.createObjectNode().put("user_input", "q2"), null);
    store.scoring(queued.id(), "answer-model");
    store.complete(queued.id(), JSON.createObjectNode().put("score", 0.9), "judge-model");

    var done = store.get(workspace, queued.id());
    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(done.totalCases()).isEqualTo(2);
    assertThat(done.completedCases()).isEqualTo(2);
    assertThat(done.gitSha()).isEqualTo("abc123");
    assertThat(done.datasetSha256()).isEqualTo("a".repeat(64));
    assertThat(done.answerModel()).isEqualTo("answer-model");
    assertThat(done.evaluatorModel()).isEqualTo("judge-model");
    assertThat(done.report().path("score").asDouble()).isEqualTo(0.9);
    assertThat(done.startedAt()).isNotNull();
    assertThat(done.finishedAt()).isNotNull();
    assertThat(done.events()).hasSize(4);
    assertThat(store.records(queued.id())).extracting(record -> record.path("user_input").asText())
        .containsExactly("q1", "q2");
  }

  @Test
  void replacesARecordWithTheSameCaseAndCountsItOnce() {
    var run = store.create(workspace, "alice", "hslu", EvaluationDatasetCatalog.Mode.GOLDEN);
    store.addRecord(run.id(), "hslu", "case-1", "GOLDEN", false,
        JSON.createObjectNode().put("response", "first"), JSON.createObjectNode());
    store.addRecord(run.id(), "hslu", "case-1", "GOLDEN", true,
        JSON.createObjectNode().put("response", "second"), JSON.createObjectNode());

    assertThat(store.get(workspace, run.id()).completedCases()).isEqualTo(1);
    assertThat(store.records(run.id())).singleElement()
        .satisfies(record -> assertThat(record.path("response").asText()).isEqualTo("second"));
    assertThat(jdbc.queryForObject("select passed from evaluation_run_records", Boolean.class)).isTrue();
  }

  @Test
  void recordsAFailureByTypeOnly() {
    var run = store.create(workspace, "alice", "hslu", EvaluationDatasetCatalog.Mode.ALL);

    store.fail(run.id(), new IllegalStateException("secret detail"));

    var failed = store.get(workspace, run.id());
    assertThat(failed.status()).isEqualTo("FAILED");
    assertThat(failed.errorType()).isEqualTo("IllegalStateException");
    assertThat(failed.finishedAt()).isNotNull();
    assertThat(failed.events().toString())
        .contains("Evaluation failed: IllegalStateException").doesNotContain("secret detail");
  }

  @Test
  void listsOnlyTheWorkspaceRunsNewestFirstAndScopesLookups() {
    UUID other = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'other')", other);
    var older = store.create(workspace, "alice", "first", EvaluationDatasetCatalog.Mode.RAGAS);
    var newer = store.create(workspace, "alice", "second", EvaluationDatasetCatalog.Mode.GOLDEN);
    store.create(other, "bob", "foreign", EvaluationDatasetCatalog.Mode.RAGAS);
    jdbc.update("update evaluation_runs set created_at = now() - interval '1 hour' where id = ?", older.id());

    assertThat(store.list(workspace)).extracting(EvaluationRunStore.RunSummary::dataset)
        .containsExactly("second", "first");
    assertThatThrownBy(() -> store.get(other, newer.id()))
        .isInstanceOf(NoSuchElementException.class).hasMessage("Evaluation run not found");
  }

  @Test
  void deletingTheWorkspaceRemovesItsRunsAndRecords() {
    var run = store.create(workspace, "alice", "hslu", EvaluationDatasetCatalog.Mode.RAGAS);
    store.addRecord(run.id(), "hslu", "case-1", "RAGAS", null,
        JSON.createObjectNode().put("user_input", "q"), JSON.createObjectNode());

    store.deleteWorkspace(workspace);

    assertThat(jdbc.queryForObject("select count(*) from evaluation_runs", Long.class)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from evaluation_run_records", Long.class)).isZero();
  }

  @Test
  void aTemporaryEvaluationWorkspaceIsDeletedWithItsJobsAndDocumentsButARealOneKeepsItsProtection() {
    var run = store.create(workspace, "alice", "all", EvaluationDatasetCatalog.Mode.ALL);
    var dataset = new EvaluationDatasetCatalog.LoadedDataset("a", EvaluationDatasetCatalog.Mode.GOLDEN,
        java.util.List.of(), java.util.List.of(), java.util.List.of(), "a".repeat(64));
    store.start(run.id(), 1, "abc", EvaluationDatasetCatalog.runFingerprint(java.util.List.of(dataset)));
    UUID temp = UUID.randomUUID();
    jdbc.update("insert into workspaces(id,name) values (?, 'temp')", temp);
    store.createTemporaryWorkspace(run.id(), "alice", () -> temp);
    for (UUID target : java.util.List.of(temp, workspace)) {
      UUID document = UUID.randomUUID();
      jdbc.update("insert into documents(id, source, workspace_id, document_type) values (?, ?, ?, 'txt')", document, "doc.txt", target);
      jdbc.update("""
          insert into indexing_jobs(id, source, status, stage, workspace_id, submitted_by, review_required)
          values (?, 'doc.txt', 'COMPLETED', 'COMPLETED', ?, 'alice', false)
          """, UUID.randomUUID(), target);
    }

    store.deleteWorkspace(temp);

    assertThat(jdbc.queryForObject("select count(*) from workspaces where id=?", Long.class, temp)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from indexing_jobs where workspace_id=?", Long.class, temp)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from documents where workspace_id=?", Long.class, temp)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from evaluation_workspaces", Long.class)).isZero();
    assertThatThrownBy(() -> store.deleteWorkspace(workspace))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThat(jdbc.queryForObject("select count(*) from documents where workspace_id=?", Long.class, workspace)).isOne();
  }
}
