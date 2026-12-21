package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.DocumentLayout;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;

class FileWorkflowStoresIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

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
  void cancelsJobsDurablyAndFencesEveryLaterWorkerWrite() {
    UUID workspace = createWorkspace("Cancel");
    UUID other = createWorkspace("Other");
    var job = jobs.create(workspace, "cancel.txt", null, "text");
    var claim = jobs.claim(job.id()).orElseThrow();
    jobs.updateStage(claim, IndexingJobStore.Stage.SCREENING);
    assertThat(jobs.cancel(job.id(), other)).isFalse();
    assertThat(jobs.cancel(job.id(), workspace)).isTrue();
    assertThat(jobs.get(job.id(), workspace).orElseThrow()).satisfies(stopped -> {
      assertThat(stopped.status()).isEqualTo("CANCELLED");
      assertThat(stopped.stage()).isEqualTo(IndexingJobStore.Stage.CANCELLED);
      assertThat(stopped.content()).isNull();
      assertThat(stopped.contentRef()).isNull();
      assertThat(stopped.nextAttemptAt()).isNull();
    });
    assertThat(jobs.claim(job.id())).isEmpty();
    assertThat(jobs.renewLease(claim)).isFalse();
    assertThat(jobs.recoverExpiredLeases()).isZero();
    assertThatThrownBy(() -> jobs.requireLease(claim)).isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThatThrownBy(() -> jobs.awaitApproval(claim, "text", "[]"))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThat(jobs.handleFailure(claim, "late provider failure", true)).isFalse();
    assertThat(jobs.approve(job.id(), workspace, "owner")).isFalse();
    assertThat(jobs.cancel(job.id(), workspace)).isFalse();
  }

  @Test
  void updateProgressRecordsCountsAndTheStepStartForTheClaimedJob() {
    UUID workspace = createWorkspace("Progress");
    var job = jobs.create(workspace, "progress.txt", null, "text");
    var claim = jobs.claim(job.id()).orElseThrow();

    jobs.updateProgress(claim, IndexingJobStore.Stage.SCREENING, 2, 8);

    assertThat(jobs.get(job.id(), workspace).orElseThrow()).satisfies(running -> {
      assertThat(running.stage()).isEqualTo(IndexingJobStore.Stage.SCREENING);
      assertThat(running.progressDone()).isEqualTo(2);
      assertThat(running.progressTotal()).isEqualTo(8);
      assertThat(running.stageElapsedMillis()).isBetween(0L, 60_000L);
    });
  }

  @Test
  void repeatingTheSameStageKeepsTheStepClockButChangingItRestartsIt() {
    UUID workspace = createWorkspace("Step clock");
    var job = jobs.create(workspace, "clock.txt", null, "text");
    var claim = jobs.claim(job.id()).orElseThrow();
    jobs.updateProgress(claim, IndexingJobStore.Stage.EMBEDDING, 1, 4);
    jdbc.update("update indexing_jobs set stage_started_at = now() - interval '1 hour' where id = ?", job.id());

    jobs.updateProgress(claim, IndexingJobStore.Stage.EMBEDDING, 2, 4);
    jobs.updateStage(claim, IndexingJobStore.Stage.EMBEDDING);
    assertThat(jobs.get(job.id(), workspace).orElseThrow()).satisfies(same -> {
      assertThat(same.stageElapsedMillis()).isGreaterThanOrEqualTo(3_600_000L);
      assertThat(same.progressDone()).isEqualTo(2);
    });

    jobs.updateStage(claim, IndexingJobStore.Stage.SAVING);
    assertThat(jobs.get(job.id(), workspace).orElseThrow()).satisfies(next -> {
      assertThat(next.stageElapsedMillis()).isBetween(0L, 60_000L);
      assertThat(next.progressDone()).isNull();
      assertThat(next.progressTotal()).isNull();
    });
  }

  @Test
  void claimingAgainResetsProgress() {
    UUID workspace = createWorkspace("Reclaim");
    var job = jobs.create(workspace, "reclaim.txt", null, "text");
    var first = jobs.claim(job.id()).orElseThrow();
    jobs.updateProgress(first, IndexingJobStore.Stage.SCREENING, 3, 5);
    jdbc.update("update indexing_jobs set status = 'QUEUED', stage = 'QUEUED' where id = ?", job.id());

    var second = jobs.claim(job.id()).orElseThrow();

    assertThat(second.attempt()).isEqualTo(first.attempt() + 1);
    assertThat(jobs.get(job.id(), workspace).orElseThrow()).satisfies(again -> {
      assertThat(again.progressDone()).isNull();
      assertThat(again.progressTotal()).isNull();
      assertThat(again.stageElapsedMillis()).isBetween(0L, 60_000L);
    });
  }

  @Test
  void progressIsHiddenUnlessTheJobIsProcessing() {
    UUID workspace = createWorkspace("Masked");
    var queued = jobs.create(workspace, "queued.txt", null, "text");
    var queuedClaim = jobs.claim(queued.id()).orElseThrow();
    jobs.updateProgress(queuedClaim, IndexingJobStore.Stage.EMBEDDING, 1, 2);
    jdbc.update("update indexing_jobs set status = 'QUEUED', stage = 'QUEUED' where id = ?", queued.id());
    var waiting = jobs.create(workspace, "waiting.txt", null, "text");
    var waitingClaim = jobs.claim(waiting.id()).orElseThrow();
    jobs.updateProgress(waitingClaim, IndexingJobStore.Stage.SCREENING, 1, 2);
    jobs.awaitApproval(waitingClaim, "text", "[]");

    for (UUID id : List.of(queued.id(), waiting.id())) {
      assertThat(jobs.get(id, workspace).orElseThrow()).satisfies(hidden -> {
        assertThat(hidden.progressDone()).isNull();
        assertThat(hidden.progressTotal()).isNull();
        assertThat(hidden.stageElapsedMillis()).isNull();
      });
    }
  }

  @Test
  void aStaleAttemptCannotWriteProgress() {
    UUID workspace = createWorkspace("Stale progress");
    var job = jobs.create(workspace, "stale.txt", null, "text");
    var claim = jobs.claim(job.id()).orElseThrow();
    jdbc.update("update indexing_jobs set attempt_count = attempt_count + 1 where id = ?", job.id());

    assertThatThrownBy(() -> jobs.updateProgress(claim, IndexingJobStore.Stage.SCREENING, 1, 2))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThat(jobs.get(job.id(), workspace).orElseThrow().progressDone()).isNull();
  }

  @Test
  void progressMustBeConsistentAndForAnActiveStage() {
    UUID workspace = createWorkspace("Invalid progress");
    var job = jobs.create(workspace, "invalid.txt", null, "text");
    var claim = jobs.claim(job.id()).orElseThrow();

    assertThatThrownBy(() -> jobs.updateProgress(claim, IndexingJobStore.Stage.EMBEDDING, 5, 4))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> jobs.updateProgress(claim, IndexingJobStore.Stage.EMBEDDING, 0, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> jobs.updateProgress(claim, IndexingJobStore.Stage.EMBEDDING, -1, 4))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> jobs.updateProgress(claim, IndexingJobStore.Stage.COMPLETED, 1, 2))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void cancelsQueuedRetryingAndReviewPendingJobsButNotSavingOrCompletedJobs() {
    UUID workspace = createWorkspace("Cancel states");
    var queued = jobs.create(workspace, "queued.txt", null, "text");
    assertThat(jobs.cancel(queued.id(), workspace)).isTrue();
    var retry = jobs.create(workspace, "retry.txt", null, "text");
    var retryClaim = jobs.claim(retry.id()).orElseThrow();
    assertThat(jobs.handleFailure(retryClaim, "retry", true)).isTrue();
    assertThat(jobs.cancel(retry.id(), workspace)).isTrue();
    var review = jobs.create(workspace, "review.txt", null, "text");
    var reviewClaim = jobs.claim(review.id()).orElseThrow();
    jobs.awaitApproval(reviewClaim, "text", "[]");
    assertThat(jobs.cancel(review.id(), workspace)).isTrue();
    var saving = jobs.create(workspace, "saving.txt", null, "text");
    var screen = jobs.claim(saving.id()).orElseThrow();
    jobs.awaitApproval(screen, "text", "[]");
    assertThat(jobs.approve(saving.id(), workspace, "owner")).isTrue();
    var save = jobs.claim(saving.id()).orElseThrow();
    jobs.updateStage(save, IndexingJobStore.Stage.SAVING);
    assertThat(jobs.cancel(saving.id(), workspace)).isFalse();
    jobs.complete(save, 2);
    assertThat(jobs.cancel(saving.id(), workspace)).isFalse();
    assertThat(jobs.get(saving.id()).orElseThrow().status()).isEqualTo("COMPLETED");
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
  void findsTheOldestUploadWithTheSameBytesOnlyInItsOwnWorkspace() {
    UUID workspaceId = createWorkspace("Content workspace");
    UUID otherWorkspace = createWorkspace("Other content workspace");
    String hash = "d".repeat(64);
    uploadedObjects.record("uploads/" + workspaceId + "/a/first.txt", workspaceId, "owner", hash);
    jdbc.update("update uploaded_objects set uploaded_at = now() - interval '1 hour' where object_key = ?",
        "uploads/" + workspaceId + "/a/first.txt");
    uploadedObjects.record("uploads/" + workspaceId + "/b/second.txt", workspaceId, "owner", hash);
    uploadedObjects.record("uploads/" + workspaceId + "/c/legacy.txt", workspaceId, "owner");

    assertThat(uploadedObjects.findByContent(workspaceId, hash)).contains("uploads/" + workspaceId + "/a/first.txt");
    assertThat(uploadedObjects.findByContent(otherWorkspace, hash)).isEmpty();
    assertThat(uploadedObjects.findByContent(workspaceId, "e".repeat(64))).isEmpty();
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

  @Test
  void lockedArtifactDoesNotBlockHeartbeatOrRecoveryForOtherJobs() {
    UUID workspace = createWorkspace("Slow PUT");
    var writer = jobs.claim(jobs.create(workspace, "slow.txt", null, "slow").id()).orElseThrow();
    var other = jobs.claim(jobs.create(workspace, "other.txt", null, "other").id()).orElseThrow();
    expireLease(other.jobId());
    var tx = new org.springframework.transaction.support.TransactionTemplate(
        new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
    tx.executeWithoutResult(status -> {
      jobs.lockArtifactWrite(writer);
      java.util.concurrent.CompletableFuture.runAsync(() -> {
        assertThat(jobs.renewLease(writer)).isTrue();
        assertThat(jobs.renewLease(other)).isTrue();
        assertThat(jobs.recoverExpiredLeases()).isZero();
      }).orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();
      expireLease(writer.jobId());
      assertThat(jobs.renewLease(writer)).isTrue();
    });
    assertThat(jobs.recoverExpiredLeases()).isZero();
    expireLease(writer.jobId());
    tx.executeWithoutResult(status -> {
      jdbc.queryForObject("select id from indexing_jobs where id=? for update", UUID.class, writer.jobId());
      assertThat(java.util.concurrent.CompletableFuture.supplyAsync(jobs::recoverExpiredLeases)
          .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join()).isZero();
    });
    assertThat(jobs.recoverExpiredLeases()).isOne();
  }

  @Test
  void cancellationFencesLateWritesAndQueuesUnpublishedKeys() {
    UUID workspace = createWorkspace("Cancelled PUT");
    var job = jobs.create(workspace, "doc.txt", "uploads/" + workspace + "/doc.txt", null, "owner");
    var claim = jobs.claim(job.id()).orElseThrow();
    assertThat(jobs.cancel(job.id(), workspace)).isTrue();
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> jobs.lockArtifactWrite(claim))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class))
        .containsExactlyInAnyOrder("approved-text/" + workspace + "/" + job.id() + ".txt",
            "approved-chunks/" + workspace + "/" + job.id() + ".json");
  }

  @Test
  void unpublishedArtifactsAreReclaimedOnlyAfterTheLastAttempt() {
    UUID workspace = createWorkspace("Interrupted PUT");
    var job = jobs.create(workspace, "doc.txt", "uploads/" + workspace + "/doc.txt", null, "owner");
    for (int attempt = 1; attempt <= 4; attempt++) {
      jobs.claim(job.id()).orElseThrow();
      expireLease(job.id());
      assertThat(jobs.recoverExpiredLeases()).isOne();
      if (attempt < 4) {
        assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class)).isEmpty();
      }
    }
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class))
        .containsExactlyInAnyOrder("approved-text/" + workspace + "/" + job.id() + ".txt",
            "approved-chunks/" + workspace + "/" + job.id() + ".json");
  }

  @Test
  void terminalLeaseExpiryQueuesBothArtifacts() {
    UUID workspace = createWorkspace("Lease cleanup");
    var job = jobs.create(workspace, "doc.txt", "uploads/" + workspace + "/doc.txt", null, "owner");
    jobs.claim(job.id()).orElseThrow();
    String text = "approved-text/" + workspace + "/" + job.id() + ".txt";
    String chunks = "approved-chunks/" + workspace + "/" + job.id() + ".json";
    jdbc.update("update indexing_jobs set attempt_count=4, content_ref=?, chunks_ref=? where id=?",
        text, chunks, job.id());
    expireLease(job.id());
    assertThat(jobs.recoverExpiredLeases()).isOne();
    assertThat(jobs.get(job.id()).orElseThrow().status()).isEqualTo("DEAD_LETTER");
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class))
        .containsExactlyInAnyOrder(text, chunks);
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
