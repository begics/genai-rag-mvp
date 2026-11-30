package com.begics.rag.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class InternalApprovedChunksControllerTest {
  private final IndexingJobStore jobs = org.mockito.Mockito.mock(IndexingJobStore.class);
  private final S3ObjectWriter objects = org.mockito.Mockito.mock(S3ObjectWriter.class);
  private final InternalApprovedChunksController controller =
      new InternalApprovedChunksController(jobs, objects);

  @Test
  void onlyReturnsChunksForAnApprovedJobInTheRequestedWorkspace() {
    UUID jobId = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String chunksRef = "approved-chunks/" + workspaceId + "/" + jobId + ".json";
    var artifact = new IndexingChunkArtifact(workspaceId, jobId, List.of(new IndexingChunk(0, "approved chunk")));
    when(jobs.get(jobId, workspaceId)).thenReturn(Optional.of(job(
        jobId, workspaceId, "PROCESSING", Instant.now(), chunksRef)));
    when(objects.readApprovedChunks(chunksRef, workspaceId, jobId)).thenReturn(artifact);

    assertThat(controller.approvedChunks(jobId, workspaceId)).isEqualTo(artifact);
    verify(objects).readApprovedChunks(chunksRef, workspaceId, jobId);
  }

  @Test
  void refusesChunksUntilTheJobIsApproved() {
    UUID jobId = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String chunksRef = "approved-chunks/" + workspaceId + "/" + jobId + ".json";
    when(jobs.get(jobId, workspaceId)).thenReturn(Optional.of(job(
        jobId, workspaceId, "AWAITING_APPROVAL", null, chunksRef)));

    assertThatThrownBy(() -> controller.approvedChunks(jobId, workspaceId))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    verify(objects, never()).readApprovedChunks(chunksRef, workspaceId, jobId);
  }

  private static IndexingJob job(
      UUID id, UUID workspaceId, String status, Instant reviewedAt, String chunksRef) {
    return new IndexingJob(id, "source.txt", null, null, status,
        status.equals("PROCESSING") ? Stage.CHUNKING : Stage.REVIEW_PENDING,
        0, null, "INDEX", workspaceId, "[]", Instant.now(), "uploader",
        reviewedAt == null ? null : "owner", reviewedAt, null, null, null, null, null, 0, null, null, chunksRef);
  }
}
