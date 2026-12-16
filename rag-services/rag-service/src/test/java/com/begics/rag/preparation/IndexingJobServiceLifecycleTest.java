package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import io.opentelemetry.api.OpenTelemetry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class IndexingJobServiceLifecycleTest {
  private final IndexingJobStore jobs = mock(IndexingJobStore.class);
  private final IndexingJobWorker worker = mock(IndexingJobWorker.class);
  private final S3DocumentReader documents = mock(S3DocumentReader.class);
  private final S3ObjectWriter approvedText = mock(S3ObjectWriter.class);
  private final IndexingJobService service = new IndexingJobService(
      jobs, worker, documents, approvedText, new IndexingJobDispatchTracker(), OpenTelemetry.noop());
  private final UUID workspace = UUID.randomUUID();
  private final UUID id = UUID.randomUUID();

  private IndexingJob job(String status, Stage stage, String contentRef, String chunksRef) {
    return new IndexingJob(id, "manual.pdf", null, null, status, stage, 0, null, "INDEX", workspace,
        "[]", null, "alice", null, null, null, null, null, null, null, 0, null, contentRef, chunksRef);
  }

  private static void assertStatus(Runnable call, HttpStatus status) {
    assertThatThrownBy(call::run).isInstanceOfSatisfying(ResponseStatusException.class,
        failure -> assertThat(failure.getStatusCode()).isEqualTo(status));
  }

  @Test
  void reportsMissingJobsAndConflictingDecisions() {
    when(jobs.get(id, workspace)).thenReturn(Optional.empty());
    assertStatus(() -> service.get(id, workspace), HttpStatus.NOT_FOUND);
    assertStatus(() -> service.approve(id, workspace, "reviewer"), HttpStatus.NOT_FOUND);
    assertStatus(() -> service.reject(id, workspace, "reviewer"), HttpStatus.NOT_FOUND);
    assertStatus(() -> service.cancel(id, workspace), HttpStatus.NOT_FOUND);

    when(jobs.get(id, workspace)).thenReturn(Optional.of(job("QUEUED", Stage.QUEUED, null, null)));
    when(jobs.approve(id, workspace, "reviewer")).thenReturn(false);
    when(jobs.reject(id, workspace, "reviewer")).thenReturn(false);
    assertStatus(() -> service.approve(id, workspace, "reviewer"), HttpStatus.CONFLICT);
    assertStatus(() -> service.reject(id, workspace, "reviewer"), HttpStatus.CONFLICT);
    verify(worker, never()).process(any());
  }

  @Test
  void rejectionDeletesTheStagedTextAndSurvivesACleanupFailure() {
    when(jobs.get(id, workspace)).thenReturn(Optional.of(job("AWAITING_APPROVAL", Stage.REVIEW_PENDING, "ref/content", null)));
    when(jobs.reject(id, workspace, "reviewer")).thenReturn(true);
    doThrow(new IllegalStateException("storage down")).when(approvedText).delete("ref/content");

    assertThat(service.reject(id, workspace, "reviewer").id()).isEqualTo(id);

    verify(approvedText).delete("ref/content");
  }

  @Test
  void cancellationDeletesStagedTextAndChunksAndSurvivesACleanupFailure() {
    var running = job("PROCESSING", Stage.CHUNKING, "ref/content", "ref/chunks");
    when(jobs.get(id, workspace)).thenReturn(Optional.of(running));
    when(jobs.cancel(id, workspace)).thenReturn(true);
    doThrow(new IllegalStateException("storage down")).when(approvedText).delete("ref/content");

    service.cancel(id, workspace);

    verify(approvedText).delete("ref/content");
    verify(approvedText).delete("ref/chunks");
  }

  @Test
  void cancellationWithoutStagedObjectsDeletesNothing() {
    when(jobs.get(id, workspace)).thenReturn(Optional.of(job("QUEUED", Stage.QUEUED, null, null)));
    when(jobs.cancel(id, workspace)).thenReturn(true);

    service.cancel(id, workspace);

    verify(approvedText, never()).delete(any());
  }

  @Test
  void refusesInvalidIdempotencyKeysBeforeTouchingTheStore() {
    var key = "not valid because of spaces";
    assertStatus(() -> service.enqueueText(new ApiModels.IngestRequest("text", "notes"),
        workspace, "alice", key), HttpStatus.BAD_REQUEST);
    verify(jobs, never()).create(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  void queuesAReembedJobAndListsRecentJobs() {
    var queued = new IndexingJob(id, "embedding-reindex", null, null, "QUEUED", Stage.QUEUED, 0, null,
        "REEMBED", workspace);
    when(jobs.createReembed(any(), any())).thenReturn(queued);
    when(jobs.recent(workspace)).thenReturn(List.of(queued));

    assertThat(service.enqueueReembed(workspace).jobType()).isEqualTo("REEMBED");
    assertThat(service.recent(workspace)).extracting(ApiModels.IndexingJobResponse::id).containsExactly(id);
  }
}
