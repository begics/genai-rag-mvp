package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.domain.InvisibleText;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.ScreeningResponseException;
import com.begics.rag.observability.JobContext;
import com.begics.rag.observability.TraceOperations;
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
import org.springframework.transaction.support.TransactionOperations;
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
  private final S3ObjectWriter approvedTextObjects;
  private final TextChunker chunker;
  private final ChunkEnricher chunkEnricher;
  private final WindowedScreening screening;
  private final ObjectMapper objectMapper;
  private final IndexingJobDispatchTracker dispatchTracker;
  private final TraceOperations tracing;
  private final IndexingLeaseKeeper leases;
  private final TransactionOperations transactions;

  @Autowired
  IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      S3ObjectWriter approvedTextObjects, DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker,
      TextChunker chunker, OpenTelemetry openTelemetry, IndexingLeaseKeeper leases,
      ChunkEnricher chunkEnricher, TransactionOperations transactions) {
    this.transactions = transactions;
    this.jobs = jobs;
    this.leases = leases;
    this.indexingTarget = indexingTarget;
    this.documents = documents;
    this.approvedTextObjects = approvedTextObjects;
    this.chunker = chunker;
    this.chunkEnricher = chunkEnricher;
    this.screening = new WindowedScreening(screening);
    this.objectMapper = objectMapper;
    this.dispatchTracker = dispatchTracker;
    this.tracing = new TraceOperations(openTelemetry);
  }

  IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      S3ObjectWriter approvedTextObjects,
      DocumentRiskScreening screening,
      ObjectMapper objectMapper, IndexingJobDispatchTracker dispatchTracker) {
    this(jobs, indexingTarget, documents, approvedTextObjects, screening, objectMapper,
        dispatchTracker, new TextChunker(), OpenTelemetry.noop(), new IndexingLeaseKeeper(jobs),
        ChunkEnricher.disabled(), TransactionOperations.withoutTransaction());
  }

  public IndexingJobWorker(
      IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents,
      DocumentRiskScreening screening, ObjectMapper objectMapper) {
    this(jobs, indexingTarget, documents, null, screening, objectMapper, new IndexingJobDispatchTracker());
  }

  public IndexingJobWorker(IndexingJobStore jobs, IndexingTarget indexingTarget, S3DocumentReader documents) {
    this(jobs, indexingTarget, documents, text -> {
      throw new IllegalStateException("Document screening is not configured");
    }, new ObjectMapper());
  }

  @Async("indexingTaskExecutor")
  public void process(UUID id) {
    try {
      JobContext context = jobs.context(id).orElse(JobContext.NONE);
      tracing.withParent(context.traceparent(), () -> {
        try (var ignored = context.open()) {
          tracing.span("indexing.job", span -> processWithinTrace(id, span));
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
        reembed(job, claim, span);
      } else {
        contentRef = job.contentRef();
        chunksRef = job.chunksRef();
        String text = null;
        DocumentLayout layout = null;
        int hiddenRemoved = 0;
        if (job.reviewedAt() == null || chunksRef == null) {
          if (contentRef != null && approvedTextObjects != null) {
            text = approvedTextObjects.readApprovedText(contentRef);
          } else if (job.content() != null) {
            InvisibleText.Cleaned cleaned = InvisibleText.clean(job.content());
            text = cleaned.text();
            hiddenRemoved = cleaned.removed();
          } else {
            DocumentParser.Result extraction = extractDocument(job, claim);
            // Hidden characters can carry instructions a reviewer cannot see; they never reach screening or the index.
            InvisibleText.Cleaned cleaned = InvisibleText.clean(extraction.markdown());
            text = cleaned.text();
            hiddenRemoved = cleaned.removed();
            layout = afterRemovals(extraction.layout(), cleaned);
          }
          if (hiddenRemoved > 0) {
            span.setAttribute("indexing.hidden_characters_removed", hiddenRemoved);
          }
          if (contentRef == null && (approvedTextObjects != null || job.screenedAt() == null)) {
            jobs.requireLease(claim);
            String approvedText = text;
            contentRef = approvedTextObjects == null ? text : writeArtifact(claim,
                () -> approvedTextObjects.writeApprovedText(job.workspaceId(), id, approvedText));
            if (layout == null) {
              jobs.saveScreeningText(claim, contentRef);
            } else {
              jobs.saveScreeningText(claim, contentRef, layout);
            }
          }
        }
        if (job.screenedAt() == null) {
          String screeningText = text;
          screenAndAwaitApproval(claim, contentRef, screeningText, hiddenRemoved);
          awaitingApproval = true;
        } else {
          if (job.reviewedAt() == null) {
            throw new IllegalStateException("Indexing job has not been approved");
          }
          DocumentLayout approvedLayout = chunksRef == null
              ? jobs.documentLayout(id, job.workspaceId()).orElse(null) : null;
          boolean staging = chunksRef == null;
          chunksRef = prepareApprovedChunks(job, claim, text, approvedLayout, chunksRef);
          if (staging && chunksRef != null) {
            jobs.saveChunksReference(claim, chunksRef);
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
      // A retryable failure implies failedJob != null.
      if (approvedTextObjects != null && (!retryable || failedJob.attemptCount() >= IndexingJobStore.MAX_PROCESSING_ATTEMPTS)) {
        deleteArtifact(id, contentRef);
        deleteArtifact(id, chunksRef != null ? chunksRef : failedJob == null ? null : failedJob.chunksRef());
      }
      logger.warn("Indexing job {} failed ({})", id, exception.getClass().getSimpleName());
    }
  }

  private void reembed(IndexingJob job, Claim claim, Span span) {
    jobs.updateStage(claim, Stage.REINDEXING);
    int chunks = tracing.span("indexing.reembed", ignored ->
        indexingTarget.reindexMissingEmbeddings(new IndexingTarget.ReindexRequest(job.workspaceId()))
            .chunksEmbedded());
    jobs.complete(claim, chunks);
    span.setAttribute("indexing.chunk_count", chunks);
  }

  private DocumentParser.Result extractDocument(IndexingJob job, Claim claim) {
    return tracing.span("indexing.read_and_extract", readSpan -> {
      readSpan.setAttribute("indexing.source_type", sourceType(job.objectKey()));
      jobs.updateStage(claim, S3DocumentReader.isTranscribable(job.objectKey())
          ? Stage.TRANSCRIBING : Stage.READING);
      DocumentParser.Result extracted = documents.readWithLayout(job.objectKey(), readStage ->
          jobs.updateStage(claim, switch (readStage) {
            case SCANNING -> Stage.SCANNING;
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
  }

  private void screenAndAwaitApproval(Claim claim, String contentRef, String text, int hiddenRemoved) {
    jobs.updateStage(claim, Stage.SCREENING);
    DocumentRiskScreening.ScreeningResult result = tracing.span("indexing.screening", screeningSpan -> {
      screeningSpan.setAttribute("indexing.screening.input_character_count", text.length());
      return screening.screen(text, (windowsDone, windowCount) -> {
        jobs.requireLease(claim);
        if (windowCount > 1) {
          jobs.updateProgress(claim, Stage.SCREENING, windowsDone, windowCount);
        }
      });
    });
    java.util.List<DocumentRiskScreening.Finding> all = new java.util.ArrayList<>();
    if (hiddenRemoved > 0) {
      all.add(hiddenTextFinding(hiddenRemoved));
    }
    if (result != null && result.findings() != null) {
      all.addAll(result.findings());
    }
    String findings;
    try {
      findings = objectMapper.writeValueAsString(all);
    } catch (Exception exception) {
      throw new IllegalStateException("Could not serialize document screening findings", exception);
    }
    jobs.awaitApproval(claim, contentRef, findings);
  }

  static DocumentRiskScreening.Finding hiddenTextFinding(int removed) {
    return new DocumentRiskScreening.Finding("HIDDEN_TEXT",
        removed + (removed == 1 ? " invisible character was" : " invisible characters were")
            + " removed before screening (Unicode tag, zero-width or text-direction characters). They can hide"
            + " instructions from readers while a model still reads them.",
        "Whole document", "Removed automatically. Check where the document came from before approving it.");
  }

  /** The converter's page spans and text hash moved to the cleaned text; a span that became empty is dropped. */
  static DocumentLayout afterRemovals(DocumentLayout layout, InvisibleText.Cleaned cleaned) {
    if (layout == null || cleaned.removed() == 0) return layout;
    java.util.List<DocumentLayout.PageSpan> spans = new java.util.ArrayList<>();
    for (DocumentLayout.PageSpan span : layout.pageSpans()) {
      int start = cleaned.map(span.start());
      int end = cleaned.map(span.end());
      if (end > start) spans.add(new DocumentLayout.PageSpan(start, end, span.pageNumber()));
    }
    String hash = layout.pageTextHash() == null ? null : DocumentLayout.textHash(cleaned.text());
    return new DocumentLayout(layout.physicalPages(), layout.detectedPictures(), layout.detectedTables(),
        hash == null ? java.util.List.of() : spans, hash, layout.slideCount());
  }

  private String prepareApprovedChunks(
      IndexingJob job, Claim claim, String text, DocumentLayout approvedLayout, String chunksRef) {
    jobs.updateStage(claim, Stage.CHUNKING);
    if (chunksRef != null) {
      return chunksRef;
    }
    if (text == null || text.isBlank()) {
      throw new IllegalStateException("Approved document text is not available for chunking");
    }
    var chunks = chunkEnricher.enrich(chunker.split(text, approvedLayout));
    if (chunks.isEmpty()) {
      throw new ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, "Document contains no extractable text");
    }
    if (approvedTextObjects == null) {
      return null;
    }
    DocumentLayout counts = approvedLayout == null ? null
        : new DocumentLayout(approvedLayout.physicalPages(), approvedLayout.detectedPictures(),
            approvedLayout.detectedTables(), List.of(), null, approvedLayout.slideCount());
    var artifact = new IndexingChunkArtifact(
        job.workspaceId(), job.id(), chunks, ExtractedTextStatistics.calculate(text), counts);
    return writeArtifact(claim, () -> approvedTextObjects.writeApprovedChunks(artifact));
  }

  private String writeArtifact(Claim claim, java.util.function.Supplier<String> write) {
    return transactions.execute(status -> {
      jobs.lockArtifactWrite(claim);
      String key = write.get();
      jobs.renewLease(claim);
      return key;
    });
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
