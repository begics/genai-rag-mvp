package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.ScreeningResponseException;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.Claim;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.exception.AbortedException;
import software.amazon.awssdk.core.exception.RetryableException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.ObjectMapper;

/** Failure classification, cleanup and the less common paths through one indexing job. */
@Tag("error")
class IndexingJobWorkerOutcomesTest {
  private static final UUID WORKSPACE = UUID.fromString("9b8a7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");

  private final IndexingJobStore jobs = mock(IndexingJobStore.class);
  private final IndexingTarget indexingTarget = mock(IndexingTarget.class);
  private final S3DocumentReader documents = mock(S3DocumentReader.class);
  private final DocumentRiskScreening screening = mock(DocumentRiskScreening.class);
  private final S3ObjectWriter objects = mock(S3ObjectWriter.class);
  private final UUID id = UUID.randomUUID();
  private final Claim claim = new Claim(id, 1);

  private IndexingJobWorker worker(S3ObjectWriter writer) {
    when(jobs.claim(id)).thenReturn(Optional.of(claim));
    when(jobs.handleFailure(any(), any(), anyBoolean())).thenReturn(true);
    return new IndexingJobWorker(jobs, indexingTarget, documents, writer, screening, new ObjectMapper(),
        new IndexingJobDispatchTracker());
  }

  private IndexingJob unscreened(String key, Stage stage) {
    return new IndexingJob(id, key, key, null, "PROCESSING", stage, 0, null, "INDEX", WORKSPACE);
  }

  private IndexingJob approved(String content, String contentRef, String chunksRef, int attempts) {
    return new IndexingJob(id, "reviewed.txt", null, content, "PROCESSING", Stage.CHUNKING, 0, null, "INDEX",
        WORKSPACE, "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null, null,
        attempts, null, contentRef, chunksRef);
  }

  private boolean retryableWhenScreeningThrows(RuntimeException failure, Stage stage) {
    Mockito.reset(jobs, documents, screening);
    IndexingJobWorker worker = worker(null);
    String key = "uploads/" + WORKSPACE + "/file/notes.txt";
    when(jobs.get(id)).thenReturn(Optional.of(unscreened(key, stage)));
    when(documents.readWithLayout(eq(key), any())).thenReturn(new DocumentParser.Result("text", null));
    when(screening.evaluate("text")).thenThrow(failure);

    worker.process(id);

    ArgumentCaptor<Boolean> retryable = ArgumentCaptor.forClass(Boolean.class);
    verify(jobs).handleFailure(eq(claim), any(), retryable.capture());
    return retryable.getValue();
  }

  private static RuntimeException wrapping(Throwable cause) {
    return new IllegalStateException("provider call failed", cause);
  }

  @Test
  void retriesFailuresThatLookTransient() throws Exception {
    List<RuntimeException> transientFailures = List.of(
        new ResourceAccessException("connection reset"),
        wrapping(new ConnectException("refused")),
        wrapping(new SocketTimeoutException("read timed out")),
        wrapping(new UnknownHostException("provider.example")),
        wrapping(new HttpTimeoutException("request timed out")),
        new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS),
        new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR),
        new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS),
        new ResponseStatusException(HttpStatus.BAD_GATEWAY),
        (S3Exception) S3Exception.builder().statusCode(503).message("slow down").build(),
        (S3Exception) S3Exception.builder().statusCode(429).message("throttled").build(),
        RetryableException.create("socket closed"));
    for (RuntimeException failure : transientFailures) {
      assertThat(retryableWhenScreeningThrows(failure, Stage.READING))
          .as(failure.toString()).isTrue();
    }
  }

  @Test
  void failsPermanentlyOnErrorsThatRetryingCannotFix() {
    List<RuntimeException> permanentFailures = List.of(
        new HttpClientErrorException(HttpStatus.BAD_REQUEST),
        new ResponseStatusException(HttpStatus.BAD_REQUEST),
        (S3Exception) S3Exception.builder().statusCode(404).message("missing").build(),
        AbortedException.create("aborted"),
        new IllegalArgumentException("bad input"),
        wrapping(new ScreeningResponseException("evidence")));
    for (RuntimeException failure : permanentFailures) {
      assertThat(retryableWhenScreeningThrows(failure, Stage.READING))
          .as(failure.toString()).isFalse();
    }
  }

  @Test
  void neverRetriesAJobThatFailedWhileTranscribing() {
    assertThat(retryableWhenScreeningThrows(
        new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE), Stage.TRANSCRIBING)).isFalse();
  }

  @Test
  void doesNothingWhenTheJobWasNotDispatchedToThisWorker() {
    IndexingJobWorker worker = worker(objects);
    when(jobs.claim(id)).thenReturn(Optional.empty());

    worker.process(id);

    verify(jobs, never()).get(any());
    verify(jobs, never()).handleFailure(any(), any(), anyBoolean());
  }

  @Test
  void failsWithoutRetryWhenTheJobDisappearsAfterBeingClaimed() {
    IndexingJobWorker worker = worker(objects);
    when(jobs.get(id)).thenReturn(Optional.empty());

    worker.process(id);

    verify(jobs).handleFailure(claim, "Indexing job disappeared: " + id, false);
    verify(objects, never()).delete(any());
  }

  @Test
  void failsAScreenedJobThatNobodyApproved() {
    IndexingJobWorker worker = worker(null);
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, "notes.txt", null, "text", "PROCESSING", Stage.REVIEW_PENDING, 0, null, "INDEX", WORKSPACE,
        "[]", Instant.now(), "uploader", null, null, null, null, null, null, null, 1, null, null, null)));

    worker.process(id);

    verify(jobs).handleFailure(claim, "Indexing job has not been approved", false);
    verify(indexingTarget, never()).indexDocument(any());
  }

  @Test
  void failsWithoutRetryWhenTheExtractorReturnsNothing() {
    IndexingJobWorker worker = worker(null);
    String key = "uploads/" + WORKSPACE + "/file/empty.pdf";
    when(jobs.get(id)).thenReturn(Optional.of(unscreened(key, Stage.QUEUED)));
    when(documents.readWithLayout(eq(key), any())).thenReturn(null);

    worker.process(id);

    verify(jobs).handleFailure(claim, "400 BAD_REQUEST \"S3 document contains no extractable text\"", false);
  }

  @Test
  void stagesExtractedTextWithItsLayoutAndReportsReadProgress() {
    IndexingJobWorker worker = worker(objects);
    String key = "uploads/" + WORKSPACE + "/file/scan.pdf";
    DocumentLayout layout = new DocumentLayout(2, 0, 0);
    when(jobs.get(id)).thenReturn(Optional.of(unscreened(key, Stage.QUEUED)));
    when(documents.readWithLayout(eq(key), any())).thenAnswer(invocation -> {
      Consumer<S3DocumentReader.ReadStage> progress = invocation.getArgument(1);
      progress.accept(S3DocumentReader.ReadStage.SCANNING);
      progress.accept(S3DocumentReader.ReadStage.DOCLING);
      return new DocumentParser.Result("Extracted text.", layout);
    });
    when(objects.writeApprovedText(WORKSPACE, id, "Extracted text.")).thenReturn("text-ref");
    when(screening.evaluate("Extracted text.")).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

    worker.process(id);

    verify(jobs).updateStage(claim, Stage.SCANNING);
    verify(jobs, Mockito.atLeastOnce()).updateStage(claim, Stage.READING);
    verify(jobs).saveScreeningText(claim, "text-ref", layout);
    verify(jobs).awaitApproval(claim, "text-ref", "[]");
  }

  @Test
  void readsEveryKindOfSourceThroughTheExtractor() {
    for (String name : List.of("a.pdf", "a.png", "a.jpg", "a.jpeg", "a.mp3", "a.txt")) {
      Mockito.reset(jobs, documents, screening);
      IndexingJobWorker worker = worker(null);
      String key = "uploads/" + WORKSPACE + "/file/" + name;
      when(jobs.get(id)).thenReturn(Optional.of(unscreened(key, Stage.QUEUED)));
      when(documents.readWithLayout(eq(key), any())).thenReturn(new DocumentParser.Result("Text.", null));
      when(screening.evaluate("Text.")).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

      worker.process(id);

      verify(jobs).awaitApproval(claim, "Text.", "[]");
    }
  }

  @Test
  void indexesFromTheStagedChunkArtifactAndKeepsGoingWhenCleanupFails() {
    IndexingJobWorker worker = worker(objects);
    when(jobs.get(id)).thenReturn(Optional.of(approved(null, "text-ref", "chunks-ref", 1)));
    when(indexingTarget.indexDocument(any())).thenReturn(new IndexingTarget.IndexingResult("doc-1", 3));
    Mockito.doThrow(new IllegalStateException("s3 down")).when(objects).delete("text-ref");

    worker.process(id);

    verify(objects, never()).readApprovedText(any());
    verify(jobs).complete(claim, "doc-1", 3);
    verify(objects).delete("text-ref");
    verify(objects).delete("chunks-ref");
  }

  @Test
  void cancellationDuringChunkPublicationRemovesTheJustWrittenObject() {
    IndexingJobWorker worker = worker(objects);
    IndexingJob cancelled = mock(IndexingJob.class);
    when(cancelled.status()).thenReturn("CANCELLED");
    when(jobs.get(id)).thenReturn(Optional.of(approved(null, "text-ref", null, 1)), Optional.of(cancelled));
    when(objects.readApprovedText("text-ref")).thenReturn("Approved content for the index.");
    when(objects.writeApprovedChunks(any())).thenReturn("chunks-ref");
    Mockito.doThrow(new IndexingJobStore.LeaseLostException(claim)).when(jobs)
        .saveChunksReference(claim, "chunks-ref");
    worker.process(id);
    verify(objects).delete("chunks-ref");
    verify(indexingTarget, never()).indexDocument(any());
  }

  @Test
  void chunksApprovedTextWithTheStoredLayoutCountsOnly() {
    IndexingJobWorker worker = worker(objects);
    when(jobs.get(id)).thenReturn(Optional.of(approved(null, "text-ref", null, 1)));
    when(objects.readApprovedText("text-ref")).thenReturn("Approved content for the index.");
    when(jobs.documentLayout(id, WORKSPACE)).thenReturn(Optional.of(new DocumentLayout(
        2, 1, 1, List.of(new DocumentLayout.PageSpan(0, 8, 1)), DocumentLayout.textHash("Approved content for the index."), 5)));;
    when(objects.writeApprovedChunks(any(IndexingChunkArtifact.class))).thenReturn("chunks-ref");
    when(indexingTarget.indexDocument(any())).thenReturn(new IndexingTarget.IndexingResult("doc-1", 1));

    worker.process(id);

    ArgumentCaptor<IndexingChunkArtifact> artifact = ArgumentCaptor.forClass(IndexingChunkArtifact.class);
    verify(objects).writeApprovedChunks(artifact.capture());
    assertThat(artifact.getValue().layout().physicalPages()).isEqualTo(2);
    assertThat(artifact.getValue().layout().slideCount()).isEqualTo(5);
    assertThat(artifact.getValue().layout().pageSpans()).isEmpty();
    assertThat(artifact.getValue().layout().pageTextHash()).isNull();
    verify(jobs).saveChunksReference(claim, "chunks-ref");
    verify(jobs).complete(claim, "doc-1", 1);
  }

  @Test
  void indexesApprovedInlineTextWithoutAnObjectStore() {
    IndexingJobWorker worker = worker(null);
    when(jobs.get(id)).thenReturn(Optional.of(approved("Approved inline text.", null, null, 1)));
    when(indexingTarget.indexDocument(any())).thenReturn(new IndexingTarget.IndexingResult("doc-1", 1));

    worker.process(id);

    verify(jobs).updateStage(claim, Stage.CHUNKING);
    verify(jobs).complete(claim, "doc-1", 1);
    verify(jobs, never()).saveChunksReference(any(), any());
  }

  @Test
  void failsWithoutRetryAndCleansUpWhenTheApprovedTextIsBlank() {
    IndexingJobWorker worker = worker(objects);
    when(jobs.get(id)).thenReturn(Optional.of(approved(null, "text-ref", null, 1)));
    when(objects.readApprovedText("text-ref")).thenReturn("  ");

    worker.process(id);

    verify(jobs).handleFailure(claim, "Approved document text is not available for chunking", false);
    verify(objects).delete("text-ref");
    verify(indexingTarget, never()).indexDocument(any());
  }

  @Test
  void keepsArtifactsForARetryAndDeletesThemOnTheFinalAttempt() {
    IndexingJobWorker worker = worker(objects);
    when(indexingTarget.indexDocument(any()))
        .thenThrow(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));

    when(jobs.get(id)).thenReturn(Optional.of(approved(null, "text-ref", "chunks-ref", 1)));
    worker.process(id);
    verify(objects, never()).delete(any());

    when(jobs.get(id)).thenReturn(Optional.of(approved(null, "text-ref", "chunks-ref", 4)));
    worker.process(id);
    verify(objects).delete("text-ref");
    verify(objects).delete("chunks-ref");
  }
}
