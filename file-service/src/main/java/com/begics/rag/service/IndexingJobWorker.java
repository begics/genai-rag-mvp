package com.begics.rag.service;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.ScreeningResponseException;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.ObjectMapper;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.UUID;

@Component
public class IndexingJobWorker {
  private static final Logger logger = LoggerFactory.getLogger(IndexingJobWorker.class);
  private final IndexingJobStore jobs;
  private final IndexingTarget indexingTarget;
  private final S3DocumentReader documents;
  private final TextChunker chunker;
  private final DocumentRiskScreening screening;
  private final ObjectMapper objectMapper;
  private final IndexingJobDispatchTracker dispatchTracker;
  private final TraceOperations tracing;

  @Autowired
  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents, TextChunker chunker,
      DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker, OpenTelemetry openTelemetry) {
    this.jobs = jobs;
    this.indexingTarget = indexingTarget;
    this.documents = documents;
    this.chunker = chunker;
    this.screening = screening;
    this.objectMapper = objectMapper;
    this.dispatchTracker = dispatchTracker;
    this.tracing = new TraceOperations(openTelemetry);
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker) {
    this(jobs, indexingTarget, documents, new TextChunker(), screening, objectMapper,
        dispatchTracker, OpenTelemetry.noop());
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      DocumentRiskScreening screening, ObjectMapper objectMapper) {
    this(jobs, indexingTarget, documents, new TextChunker(), screening, objectMapper,
        new IndexingJobDispatchTracker(), OpenTelemetry.noop());
  }

  public IndexingJobWorker(IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents) {
    this(jobs, indexingTarget, documents, new TextChunker(), text -> {
      throw new IllegalStateException("Document screening is not configured");
    }, new ObjectMapper(), new IndexingJobDispatchTracker(), OpenTelemetry.noop());
  }

  @Async("indexingTaskExecutor")
  public void process(UUID id) {
    try {
      java.util.Optional<String> traceContext = jobs.traceparent(id);
      String traceparent = traceContext == null ? null : traceContext.orElse(null);
      tracing.withParent(traceparent,
          () -> {
            tracing.span("indexing.job", span -> processWithinTrace(id, span));
            return null;
          });
    } finally {
      dispatchTracker.finished(id);
    }
  }

  private Void processWithinTrace(UUID id, Span span) {
    span.setAttribute("indexing.job_id", id.toString());
    if (!jobs.markProcessing(id)) {
      span.setAttribute("indexing.outcome", "not_dispatched");
      return null;
    }
    boolean awaitingApproval = false;
    try {
      IndexingJob job = jobs.get(id)
          .orElseThrow(() -> new IllegalStateException("Indexing job disappeared: " + id));
      span.setAttribute("indexing.job_type", job.jobType());
      if ("REEMBED".equals(job.jobType())) {
        jobs.updateStage(id, Stage.REINDEXING);
        int chunks = tracing.span("indexing.reembed", ignored ->
            indexingTarget.reindexMissingEmbeddings(new IndexingTarget.ReindexRequest(job.workspaceId()))
                .chunksEmbedded());
        jobs.complete(id, chunks);
        span.setAttribute("indexing.chunk_count", chunks);
      } else {
        String text = job.content() != null
            ? job.content()
            : tracing.span("indexing.read_and_extract", readSpan -> {
              readSpan.setAttribute("indexing.source_type", sourceType(job.objectKey()));
              jobs.updateStage(id, S3DocumentReader.isTranscribable(job.objectKey())
                  ? Stage.TRANSCRIBING : Stage.READING);
              String extracted = documents.read(job.objectKey(), readStage ->
                  jobs.updateStage(id, switch (readStage) {
                    case DOCLING -> Stage.READING;
                  }));
              if (extracted == null || extracted.isBlank()) {
                throw new ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "S3 document contains no extractable text");
              }
              readSpan.setAttribute("indexing.extracted_character_count", extracted.length());
              jobs.saveScreeningText(id, extracted);
              return extracted;
            });
        if (job.screenedAt() == null) {
          jobs.updateStage(id, Stage.SCREENING);
          String screeningText = text;
          DocumentRiskScreening.ScreeningResult result = tracing.span("indexing.screening", screeningSpan -> {
            screeningSpan.setAttribute("indexing.screening.input_character_count", screeningText.length());
            return screening.evaluate(screeningText);
          });
          String findings;
          try {
            findings = objectMapper.writeValueAsString(result.findings());
          } catch (Exception exception) {
            throw new IllegalStateException("Could not serialize document screening findings", exception);
          }
          jobs.awaitApproval(id, text, findings);
          awaitingApproval = true;
        } else {
          if (job.reviewedAt() == null) {
            throw new IllegalStateException("Indexing job has not been approved");
          }
          jobs.updateStage(id, Stage.CHUNKING);
          List<String> chunks = chunker.split(text);
          if (chunks.isEmpty()) {
            throw new ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "Document contains no extractable text");
          }
          var result = tracing.span("indexing.index_approved_document", ignored ->
              indexingTarget.indexChunks(
                  new IndexingTarget.IndexChunksRequest(job.source(), chunks, job.workspaceId(), id)));
          jobs.complete(id, result.documentId(), result.chunks());
          span.setAttribute("indexing.chunk_count", result.chunks());
        }
      }
      span.setAttribute("indexing.outcome", awaitingApproval ? "awaiting_approval" : "completed");
    } catch (RuntimeException exception) {
      span.setAttribute("error.type", exception.getClass().getName());
      span.setStatus(StatusCode.ERROR);
      IndexingJob failedJob = jobs.get(id).orElse(null);
      boolean retryable = failedJob != null
          && failedJob.stage() != Stage.TRANSCRIBING
          && isRetryable(exception);
      span.setAttribute("indexing.outcome", retryable ? "retry_scheduled" : "failed");
      jobs.handleFailure(id, exception.getMessage(), retryable);
      logger.warn("Indexing job {} failed ({})", id, exception.getClass().getSimpleName());
    }
    return null;
  }

  private static String sourceType(String key) {
    String lower = key.toLowerCase(java.util.Locale.ROOT);
    if (lower.endsWith(".pdf")) return "pdf";
    if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image";
    if (S3DocumentReader.isTranscribable(key)) return "media";
    return "text";
  }

  private static boolean isRetryable(Throwable exception) {
    for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
      if (cause instanceof ScreeningResponseException) {
        return false;
      }
      if (cause instanceof ResourceAccessException
          || cause instanceof ConnectException
          || cause instanceof SocketTimeoutException
          || cause instanceof UnknownHostException
          || cause instanceof HttpTimeoutException) {
        return true;
      }
      if (cause instanceof RestClientResponseException response) {
        int status = response.getStatusCode().value();
        return status == 429 || status >= 500;
      }
      if (cause instanceof ResponseStatusException response) {
        int status = response.getStatusCode().value();
        return status == 429 || status >= 500;
      }
      if (cause instanceof S3Exception response) {
        int status = response.statusCode();
        return status == 429 || status >= 500;
      }
      if (cause instanceof SdkException sdkException && sdkException.retryable()) {
        return true;
      }
    }
    return false;
  }
}
