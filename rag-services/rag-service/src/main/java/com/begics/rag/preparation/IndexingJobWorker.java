package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.ScreeningResponseException;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.BudgetUserContext;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.Claim;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.LeaseLostException;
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
import java.util.LinkedHashMap;

@Component
public class IndexingJobWorker {
  private static final Logger logger = LoggerFactory.getLogger(IndexingJobWorker.class);
  private final IndexingJobStore jobs;
  private final IndexingTarget indexingTarget;
  private final S3DocumentReader documents;
  private final S3ObjectWriter approvedTextObjects;
  private final TextChunker chunker;
  private final DocumentRiskScreening screening;
  private final ObjectMapper objectMapper;
  private final IndexingJobDispatchTracker dispatchTracker;
  private final TraceOperations tracing;
  private final IndexingLeaseKeeper leases;

  @Autowired
  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      S3ObjectWriter approvedTextObjects, DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker,
      TextChunker chunker, OpenTelemetry openTelemetry, IndexingLeaseKeeper leases) {
    this.jobs = jobs;
    this.leases = leases;
    this.indexingTarget = indexingTarget;
    this.documents = documents;
    this.approvedTextObjects = approvedTextObjects;
    this.chunker = chunker;
    this.screening = screening;
    this.objectMapper = objectMapper;
    this.dispatchTracker = dispatchTracker;
    this.tracing = new TraceOperations(openTelemetry);
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      S3ObjectWriter approvedTextObjects, DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker,
      TextChunker chunker, OpenTelemetry openTelemetry) {
    this(jobs, indexingTarget, documents, approvedTextObjects, screening, objectMapper,
        dispatchTracker, chunker, openTelemetry, new IndexingLeaseKeeper(jobs));
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      S3ObjectWriter approvedTextObjects,
      DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker) {
    this(jobs, indexingTarget, documents, approvedTextObjects, screening, objectMapper,
        dispatchTracker, new TextChunker(), OpenTelemetry.noop());
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      S3ObjectWriter approvedTextObjects, DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker, OpenTelemetry openTelemetry) {
    this(jobs, indexingTarget, documents, approvedTextObjects, screening, objectMapper,
        dispatchTracker, new TextChunker(), openTelemetry);
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      DocumentRiskScreening screening, ObjectMapper objectMapper) {
    this(jobs, indexingTarget, documents, null, screening, objectMapper,
        new IndexingJobDispatchTracker(), new TextChunker(), OpenTelemetry.noop());
  }

  public IndexingJobWorker(IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents) {
    this(jobs, indexingTarget, documents, null, text -> {
      throw new IllegalStateException("Document screening is not configured");
    }, new ObjectMapper(), new IndexingJobDispatchTracker(), new TextChunker(), OpenTelemetry.noop());
  }

  @Async("indexingTaskExecutor")
  public void process(UUID id) {
    try {
      java.util.Optional<String> traceContext = jobs.traceparent(id);
      String traceparent = traceContext == null ? null : traceContext.orElse(null);
      tracing.withParent(traceparent, () -> {
        var budgetUser = jobs.budgetUser(id);
        try (var budgetScope = BudgetUserContext.open(budgetUser == null ? null : budgetUser.orElse(null))) {
          var usage = jobs.usageContext(id);
          if (usage != null && usage.isPresent()) {
            try (var ignored = usage.get().makeCurrent()) {
              tracing.span("indexing.job", span -> processWithinTrace(id, span));
            }
          } else {
            tracing.span("indexing.job", span -> processWithinTrace(id, span));
          }
        }
        return null;
      });
    } finally {
      dispatchTracker.finished(id);
    }
  }

  private Void processWithinTrace(UUID id, Span span) {
    span.setAttribute("indexing.job_id", id.toString());
    Claim claim = jobs.claim(id).orElse(null);
    if (claim == null) {
      span.setAttribute("indexing.outcome", "not_dispatched");
      return null;
    }
    span.setAttribute("indexing.attempt", claim.attempt());
    leases.hold(claim);
    try {
      runClaimed(id, claim, span);
    } finally {
      leases.release(claim);
    }
    return null;
  }

  private void runClaimed(UUID id, Claim claim, Span span) {
    boolean awaitingApproval = false;
    String contentRef = null;
    String chunksRef = null;
    try {
      IndexingJob job = jobs.get(id)
          .orElseThrow(() -> new IllegalStateException("Indexing job disappeared: " + id));
      span.setAttribute("indexing.job_type", job.jobType());
      if ("REEMBED".equals(job.jobType())) {
        jobs.updateStage(claim, Stage.REINDEXING);
        int chunks = tracing.span("indexing.reembed", ignored ->
            indexingTarget.reindexMissingEmbeddings(new IndexingTarget.ReindexRequest(job.workspaceId()))
                .chunksEmbedded());
        jobs.complete(claim, chunks);
        span.setAttribute("indexing.chunk_count", chunks);
      } else {
        contentRef = job.contentRef();
        chunksRef = job.chunksRef();
        String text = null;
        DocumentLayout layout = null;
        if (job.reviewedAt() == null || chunksRef == null) {
          if (contentRef != null && approvedTextObjects != null) {
            text = approvedTextObjects.readApprovedText(contentRef);
          } else if (job.content() != null) {
            text = job.content();
          } else {
            DocumentParser.Result extraction = tracing.span("indexing.read_and_extract", readSpan -> {
                readSpan.setAttribute("indexing.source_type", sourceType(job.objectKey()));
                jobs.updateStage(claim, S3DocumentReader.isTranscribable(job.objectKey())
                    ? Stage.TRANSCRIBING : Stage.READING);
                DocumentParser.Result extracted = documents.readWithLayout(job.objectKey(), readStage ->
                    jobs.updateStage(claim, switch (readStage) {
                      case DOCLING -> Stage.READING;
                    }));
                if (extracted == null || extracted.markdown() == null || extracted.markdown().isBlank()) {
                  throw new ResponseStatusException(
                      org.springframework.http.HttpStatus.BAD_REQUEST,
                      "S3 document contains no extractable text");
                }
                readSpan.setAttribute("indexing.extracted_character_count", extracted.markdown().length());
                return extracted;
              });
            text = extraction.markdown();
            layout = extraction.layout();
          }
          if (contentRef == null && (approvedTextObjects != null || job.screenedAt() == null)) {
            jobs.requireLease(claim);
            contentRef = approvedTextObjects == null
                ? text : approvedTextObjects.writeApprovedText(job.workspaceId(), id, text);
            if (layout == null) {
              jobs.saveScreeningText(claim, contentRef);
            } else {
              jobs.saveScreeningText(claim, contentRef, layout);
            }
          }
        }
        if (job.screenedAt() == null) {
          jobs.updateStage(claim, Stage.SCREENING);
          String screeningText = text;
          DocumentRiskScreening.ScreeningResult result = tracing.span("indexing.screening", screeningSpan -> {
            screeningSpan.setAttribute("indexing.screening.input_character_count", screeningText.length());
            return screenInWindows(screeningText, claim);
          });
          String findings;
          try {
            findings = objectMapper.writeValueAsString(result.findings());
          } catch (Exception exception) {
            throw new IllegalStateException("Could not serialize document screening findings", exception);
          }
          jobs.awaitApproval(claim, contentRef, findings);
          awaitingApproval = true;
        } else {
          if (job.reviewedAt() == null) {
            throw new IllegalStateException("Indexing job has not been approved");
          }
          if (chunksRef == null) {
            if (text == null || text.isBlank()) {
              throw new IllegalStateException("Approved document text is not available for chunking");
            }
            jobs.updateStage(claim, Stage.CHUNKING);
            DocumentLayout approvedLayout = jobs.documentLayout(id, job.workspaceId()).orElse(null);
            var chunks = chunker.split(text, approvedLayout);
            if (chunks.isEmpty()) {
              throw new ResponseStatusException(
                  org.springframework.http.HttpStatus.BAD_REQUEST, "Document contains no extractable text");
            }
            if (approvedTextObjects != null) {
              DocumentLayout counts = approvedLayout == null ? null
                  : new DocumentLayout(approvedLayout.physicalPages(), approvedLayout.detectedPictures(),
                      approvedLayout.detectedTables(), List.of(), null, approvedLayout.slideCount());
              chunksRef = approvedTextObjects.writeApprovedChunks(
                  new IndexingChunkArtifact(job.workspaceId(), id, chunks, ExtractedTextStatistics.calculate(text),
                      counts));
              jobs.saveChunksReference(claim, chunksRef);
            }
          } else {
            jobs.updateStage(claim, Stage.CHUNKING);
          }
          var result = tracing.span("indexing.index_approved_document", ignored ->
              indexingTarget.indexDocument(
                  new IndexingTarget.IndexDocumentRequest(job.source(), job.workspaceId(), id)));
          jobs.complete(claim, result.documentId(), result.chunks());
          if (approvedTextObjects != null) {
            deleteArtifact(id, contentRef);
            deleteArtifact(id, chunksRef);
          }
          span.setAttribute("indexing.chunk_count", result.chunks());
        }
      }
      span.setAttribute("indexing.outcome", awaitingApproval ? "awaiting_approval" : "completed");
    } catch (RuntimeException exception) {
      if (leaseLost(exception)) {
        if (jobs.get(id).map(job -> "CANCELLED".equals(job.status())).orElse(false)) {
          if (approvedTextObjects != null) {
            deleteArtifact(id, contentRef);
            deleteArtifact(id, chunksRef);
          }
          span.setAttribute("indexing.outcome", "cancelled");
          logger.info("Indexing job {} attempt {} stopped by user", id, claim.attempt());
          return;
        }
        span.setAttribute("indexing.outcome", "lease_lost");
        logger.warn("Indexing job {} attempt {} stopped: another attempt owns the job",
            id, claim.attempt());
        return;
      }
      span.setAttribute("error.type", exception.getClass().getName());
      span.setStatus(StatusCode.ERROR);
      IndexingJob failedJob = jobs.get(id).orElse(null);
      boolean retryable = failedJob != null
          && failedJob.stage() != Stage.TRANSCRIBING
          && isRetryable(exception);
      span.setAttribute("indexing.outcome", retryable ? "retry_scheduled" : "failed");
      if (!jobs.handleFailure(claim, exception.getMessage(), retryable)) {
        span.setAttribute("indexing.outcome", "lease_lost");
        logger.warn("Indexing job {} attempt {} failed after losing its lease ({})",
            id, claim.attempt(), exception.getClass().getSimpleName());
        return;
      }
      if (approvedTextObjects != null
          && (!retryable || failedJob != null && failedJob.attemptCount() >= 4)) {
        deleteArtifact(id, contentRef);
        deleteArtifact(id, chunksRef != null ? chunksRef : failedJob == null ? null : failedJob.chunksRef());
      }
      logger.warn("Indexing job {} failed ({})", id, exception.getClass().getSimpleName());
    }
  }

  private static boolean leaseLost(Throwable exception) {
    for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
      if (cause instanceof LeaseLostException) {
        return true;
      }
    }
    return false;
  }

  private void deleteArtifact(UUID jobId, String contentRef) {
    if (contentRef == null || contentRef.isBlank()) {
      return;
    }
    try {
      approvedTextObjects.delete(contentRef);
    } catch (RuntimeException exception) {
      logger.warn("Approved text cleanup for job {} failed ({})", jobId, exception.getClass().getSimpleName());
    }
  }

  private DocumentRiskScreening.ScreeningResult screenInWindows(String text, Claim claim) {
    final int maxWindow = 100_000;
    final int overlap = 300;
    if (text.length() <= maxWindow) {
      jobs.requireLease(claim);
      return screening.evaluate(text);
    }
    LinkedHashMap<String, DocumentRiskScreening.Finding> findings = new LinkedHashMap<>();
    for (int start = 0; start < text.length(); start += maxWindow - overlap) {
      jobs.requireLease(claim);
      int end = Math.min(text.length(), start + maxWindow);
      String window = text.substring(start, end);
      DocumentRiskScreening.ScreeningResult result = screening.evaluate(window);
      if (result != null && result.findings() != null) {
        for (DocumentRiskScreening.Finding finding : result.findings()) {
          int localOffset = Math.max(0, window.indexOf(finding.evidence()));
          int absoluteOffset = start + localOffset;
          String identity = finding.category() + ":" + absoluteOffset + ":" + finding.evidence();
          String location = "Excerpt at character " + (start + 1) + "; " + finding.location();
          findings.putIfAbsent(identity, new DocumentRiskScreening.Finding(
              finding.category(), finding.evidence(), location, finding.uncertainty()));
        }
      }
      if (end == text.length()) {
        break;
      }
    }
    return new DocumentRiskScreening.ScreeningResult(List.copyOf(findings.values()));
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
