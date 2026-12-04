package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.DocumentLayout;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class FileWorkflowStoresIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("rag")
          .withUsername("rag")
          .withPassword("rag");

  private JdbcTemplate jdbc;
  private UploadedObjectStore uploadedObjects;
  private IndexingJobStore jobs;

  @BeforeEach
  void createDatabaseSchema() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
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

    IndexingJobStore.Claim screening = jobs.claim(created.id()).orElseThrow();
    jobs.updateStage(screening, IndexingJobStore.Stage.SCREENING);
    DocumentLayout layout = new DocumentLayout(4, 2, 0,
        List.of(new DocumentLayout.PageSpan(0, 8, 1), new DocumentLayout.PageSpan(9, 14, 3)),
        DocumentLayout.textHash("Approved extracted text"), 6);
    jobs.saveScreeningText(screening, "Approved extracted text", layout);
    jobs.awaitApproval(screening, "Approved extracted text", "[{\"category\":\"evidence\"}]");
    assertThat(jobs.documentLayout(created.id(), workspaceId)).contains(layout);
    assertThat(jobs.documentLayout(created.id(), otherWorkspace)).isEmpty();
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
    IndexingJobStore.Claim indexing = jobs.claim(created.id()).orElseThrow();
    assertThat(indexing.attempt()).isEqualTo(2);
    assertThat(jobs.documentLayout(created.id(), workspaceId)).contains(layout);
    assertThatThrownBy(() -> jobs.saveScreeningText(screening, "stale", new DocumentLayout(1, 0, 0)))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThat(jobs.documentLayout(created.id(), workspaceId)).contains(layout);
    String chunksRef = "approved-chunks/" + workspaceId + "/" + created.id() + ".json";
    jobs.saveChunksReference(indexing, chunksRef);
    assertThat(jobs.get(created.id()).orElseThrow().chunksRef()).isEqualTo(chunksRef);
    jobs.complete(indexing, "rag-document-1", 3);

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

    IndexingJobStore.Claim first = jobs.claim(job.id()).orElseThrow();
    assertThat(jobs.handleFailure(first, "temporary provider failure", true)).isTrue();
    assertThat(jobs.get(job.id()).orElseThrow())
        .satisfies(retry -> {
          assertThat(retry.status()).isEqualTo("RETRY_WAIT");
          assertThat(retry.stage()).isEqualTo(IndexingJobStore.Stage.RETRY_WAIT);
          assertThat(retry.attemptCount()).isEqualTo(1);
          assertThat(retry.nextAttemptAt()).isNotNull();
        });

    jdbc.update("update indexing_jobs set next_attempt_at = now() - interval '1 second' where id = ?", job.id());
    assertThat(jobs.queuedPage(List.of(), 10)).containsExactly(job.id());
    jobs.claim(job.id()).orElseThrow();
    assertThat(jobs.recoverExpiredLeases()).as("an active lease is never reclaimed").isZero();
    assertThat(jobs.get(job.id()).orElseThrow().status()).isEqualTo("PROCESSING");
    expireLease(job.id());
    assertThat(jobs.recoverExpiredLeases()).isEqualTo(1);

    assertThat(jobs.get(job.id()).orElseThrow())
        .satisfies(recovered -> {
          assertThat(recovered.status()).isEqualTo("QUEUED");
          assertThat(recovered.stage()).isEqualTo(IndexingJobStore.Stage.QUEUED);
          assertThat(recovered.attemptCount()).isEqualTo(2);
          assertThat(recovered.nextAttemptAt()).isNull();
          assertThat(recovered.content()).isEqualTo("text to index");
        });
  }

  @Test
  void fencesAStaleWorkerOnceRecoveryHandsTheJobToANewAttempt() {
    UUID workspaceId = createWorkspace("Lease workspace");
    var job = jobs.create(workspaceId, "notes.txt", null, "text to index", "owner");
    IndexingJobStore.Claim stale = jobs.claim(job.id()).orElseThrow();
    assertThat(jobs.claim(job.id())).as("a held job cannot be claimed twice").isEmpty();
    assertThat(jobs.renewLease(stale)).isTrue();

    expireLease(job.id());
    assertThat(jobs.recoverExpiredLeases()).isEqualTo(1);
    IndexingJobStore.Claim current = jobs.claim(job.id()).orElseThrow();
    assertThat(current.attempt()).isEqualTo(stale.attempt() + 1);

    assertThat(jobs.renewLease(stale)).isFalse();
    assertThatThrownBy(() -> jobs.updateStage(stale, IndexingJobStore.Stage.CHUNKING))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThatThrownBy(() -> jobs.saveScreeningText(stale, "stale text"))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThatThrownBy(() -> jobs.complete(stale, 1))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThat(jobs.handleFailure(stale, "stale failure", false)).isFalse();
    assertThat(jobs.get(job.id()).orElseThrow())
        .satisfies(owned -> {
          assertThat(owned.status()).isEqualTo("PROCESSING");
          assertThat(owned.attemptCount()).isEqualTo(current.attempt());
          assertThat(owned.content()).isEqualTo("text to index");
        });

    jobs.updateStage(current, IndexingJobStore.Stage.CHUNKING);
    assertThat(jobs.handleFailure(current, "temporary provider failure", true)).isTrue();
    assertThat(jobs.get(job.id()).orElseThrow().status()).isEqualTo("RETRY_WAIT");
    assertThat(jdbc.queryForObject(
        "select lease_expires_at from indexing_jobs where id = ?", java.sql.Timestamp.class, job.id())).isNull();
  }

  @Test
  void failsAnInterruptedTranscriptionOnlyAfterItsLeaseExpires() {
    UUID workspaceId = createWorkspace("Transcription workspace");
    var job = jobs.create(workspaceId, "talk.mp3", "uploads/" + workspaceId + "/talk.mp3", null, "owner");
    IndexingJobStore.Claim claim = jobs.claim(job.id()).orElseThrow();
    jobs.updateStage(claim, IndexingJobStore.Stage.TRANSCRIBING);

    assertThat(jobs.recoverExpiredLeases()).isZero();
    expireLease(job.id());
    assertThat(jobs.recoverExpiredLeases()).isEqualTo(1);

    assertThat(jobs.get(job.id()).orElseThrow().status()).isEqualTo("FAILED");
  }

  private void expireLease(UUID jobId) {
    jdbc.update("update indexing_jobs set lease_expires_at = now() - interval '1 second' where id = ?", jobId);
  }

  private UUID createWorkspace(String name) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", id, name);
    return id;
  }
}
