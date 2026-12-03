package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class FileWorkflowStoresIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("file_service")
          .withUsername("file_service")
          .withPassword("file_service");

  private JdbcTemplate jdbc;
  private UploadedObjectStore uploadedObjects;
  private IndexingJobStore jobs;

  @BeforeEach
  void createDatabaseSchema() {
    var dataSource = new DriverManagerDataSource(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    new ResourceDatabasePopulator(
        new ClassPathResource("db/file-service-integration-schema.sql")).execute(dataSource);
    uploadedObjects = new UploadedObjectStore(jdbc);
    jobs = new IndexingJobStore(jdbc);
  }

  @Test
  void persistsUploadsAndScopesIdempotencyToWorkspaceAndOwner() {
    UUID firstWorkspace = createWorkspace("First");
    UUID secondWorkspace = createWorkspace("Second");
    String keyHash = "a".repeat(64);
    String firstKey = "uploads/" + firstWorkspace + "/notes.txt";
    String secondKey = "uploads/" + secondWorkspace + "/notes.txt";

    assertThat(uploadedObjects.record(firstKey, firstWorkspace, "owner", keyHash, "b".repeat(64))).isTrue();
    assertThat(uploadedObjects.record(firstKey, firstWorkspace, "owner", keyHash, "b".repeat(64))).isFalse();
    assertThat(uploadedObjects.findIdempotent(firstWorkspace, "owner", keyHash))
        .contains(new UploadedObjectStore.IdempotentUpload(firstKey, "b".repeat(64)));

    assertThat(uploadedObjects.record(secondKey, secondWorkspace, "owner", keyHash, "c".repeat(64))).isTrue();
    assertThat(uploadedObjects.findIdempotent(secondWorkspace, "owner", keyHash))
        .contains(new UploadedObjectStore.IdempotentUpload(secondKey, "c".repeat(64)));
    assertThat(jdbc.queryForObject("select count(*) from uploaded_objects", Integer.class)).isEqualTo(2);
  }

  @Test
  void persistsTheReviewApprovalAndCompletionLifecycleWithinItsWorkspace() {
    UUID workspaceId = createWorkspace("Review workspace");
    UUID otherWorkspace = createWorkspace("Other workspace");
    String key = "uploads/" + workspaceId + "/manual.txt";
    uploadedObjects.record(key, workspaceId, "uploader");

    var created = jobs.create(
        workspaceId, key, key, null, "uploader",
        "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01", "request-1");

    assertThat(created.status()).isEqualTo("QUEUED");
    assertThat(created.uploadedBy()).isEqualTo("uploader");
    assertThat(created.uploadedAt()).isNotNull();
    assertThat(jobs.create(
        workspaceId, key, key, null, "uploader",
        "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01", "request-1").id())
        .isEqualTo(created.id());
    assertThatThrownBy(() -> jobs.create(
        workspaceId, key, key, "changed", "uploader",
        "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01", "request-1"))
        .isInstanceOf(com.begics.rag.domain.IdempotencyConflictException.class);

    assertThat(jobs.markProcessing(created.id())).isTrue();
    jobs.updateStage(created.id(), IndexingJobStore.Stage.SCREENING);
    jobs.saveScreeningText(created.id(), "Approved extracted text");
    jobs.awaitApproval(created.id(), "Approved extracted text", "[{\"category\":\"evidence\"}]");
    assertThat(jobs.get(created.id()).orElseThrow())
        .satisfies(job -> {
          assertThat(job.status()).isEqualTo("AWAITING_APPROVAL");
          assertThat(job.reviewFindings().replaceAll("\\s*:\\s*", ":"))
              .isEqualTo("[{\"category\":\"evidence\"}]");
          assertThat(job.screenedAt()).isNotNull();
        });

    assertThat(jobs.approve(created.id(), otherWorkspace, "reviewer")).isFalse();
    assertThat(jobs.get(created.id(), otherWorkspace)).isEmpty();
    assertThat(jobs.approve(created.id(), workspaceId, "reviewer")).isTrue();
    assertThat(jobs.markProcessing(created.id())).isTrue();
    String chunksRef = "approved-chunks/" + workspaceId + "/" + created.id() + ".json";
    jobs.saveChunksReference(created.id(), chunksRef);
    assertThat(jobs.get(created.id()).orElseThrow().chunksRef()).isEqualTo(chunksRef);
    jobs.complete(created.id(), "rag-document-1", 3);

    assertThat(jobs.get(created.id(), workspaceId).orElseThrow())
        .satisfies(job -> {
          assertThat(job.status()).isEqualTo("COMPLETED");
          assertThat(job.stage()).isEqualTo(IndexingJobStore.Stage.COMPLETED);
          assertThat(job.chunks()).isEqualTo(3);
          assertThat(job.indexedDocumentId()).isEqualTo("rag-document-1");
          assertThat(job.reviewedBy()).isEqualTo("reviewer");
          assertThat(job.indexedAt()).isNotNull();
          assertThat(job.content()).isNull();
        });
  }

  @Test
  void persistsRetryStateAndRecoversInterruptedProcessingJobs() {
    UUID workspaceId = createWorkspace("Retry workspace");
    var job = jobs.create(workspaceId, "notes.txt", null, "text to index", "owner");

    assertThat(jobs.markProcessing(job.id())).isTrue();
    jobs.handleFailure(job.id(), "temporary provider failure", true);
    assertThat(jobs.get(job.id()).orElseThrow())
        .satisfies(retry -> {
          assertThat(retry.status()).isEqualTo("RETRY_WAIT");
          assertThat(retry.stage()).isEqualTo(IndexingJobStore.Stage.RETRY_WAIT);
          assertThat(retry.attemptCount()).isEqualTo(1);
          assertThat(retry.nextAttemptAt()).isNotNull();
        });

    jdbc.update("update indexing_jobs set next_attempt_at = now() - interval '1 second' where id = ?", job.id());
    assertThat(jobs.queuedPage(List.of(), 10)).containsExactly(job.id());
    assertThat(jobs.markProcessing(job.id())).isTrue();
    jobs.recoverProcessingJobs();

    assertThat(jobs.get(job.id()).orElseThrow())
        .satisfies(recovered -> {
          assertThat(recovered.status()).isEqualTo("QUEUED");
          assertThat(recovered.stage()).isEqualTo(IndexingJobStore.Stage.QUEUED);
          assertThat(recovered.attemptCount()).isEqualTo(2);
          assertThat(recovered.nextAttemptAt()).isNull();
          assertThat(recovered.content()).isEqualTo("text to index");
        });
  }

  private UUID createWorkspace(String name) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", id, name);
    return id;
  }
}
