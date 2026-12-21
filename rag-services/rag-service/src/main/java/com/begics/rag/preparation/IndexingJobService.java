package com.begics.rag.preparation;

import com.begics.rag.service.WorkspaceAccessService;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.IdempotencyConflictException;
import com.begics.rag.domain.IdempotencyKeys;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.storage.S3ObjectWriter;
import io.opentelemetry.api.OpenTelemetry;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class IndexingJobService {
  private static final Logger logger = LoggerFactory.getLogger(IndexingJobService.class);
  private static final int DISPATCH_PAGE_SIZE = 100;

  private final IndexingJobStore jobs;
  private final IndexingJobWorker worker;
  private final S3DocumentReader documents;
  private final S3ObjectWriter approvedTextObjects;
  private final IndexingJobDispatchTracker dispatchTracker;
  private final TraceOperations tracing;
  private final DocumentLimits limits;
  private volatile boolean recoveryComplete;

  @Autowired
  IndexingJobService(
      IndexingJobStore jobs, IndexingJobWorker worker, S3DocumentReader documents, S3ObjectWriter approvedTextObjects,
      IndexingJobDispatchTracker dispatchTracker, OpenTelemetry openTelemetry, DocumentLimits limits) {
    this.jobs = jobs;
    this.worker = worker;
    this.documents = documents;
    this.approvedTextObjects = approvedTextObjects;
    this.dispatchTracker = dispatchTracker;
    this.tracing = new TraceOperations(openTelemetry);
    this.limits = limits;
  }

  IndexingJobService(
      IndexingJobStore jobs, IndexingJobWorker worker, S3DocumentReader documents, S3ObjectWriter approvedTextObjects,
      IndexingJobDispatchTracker dispatchTracker, OpenTelemetry openTelemetry) {
    this(jobs, worker, documents, approvedTextObjects, dispatchTracker, openTelemetry, DocumentLimits.defaults());
  }

  IndexingJobService(
      IndexingJobStore jobs, IndexingJobWorker worker, S3DocumentReader documents,
      IndexingJobDispatchTracker dispatchTracker) {
    this(jobs, worker, documents, null, dispatchTracker, OpenTelemetry.noop());
  }

  IndexingJobService(
      IndexingJobStore jobs, IndexingJobWorker worker, S3DocumentReader documents,
      IndexingJobDispatchTracker dispatchTracker, OpenTelemetry openTelemetry) {
    this(jobs, worker, documents, null, dispatchTracker, openTelemetry);
  }

  public IndexingJobService(IndexingJobStore jobs, IndexingJobWorker worker, S3DocumentReader documents) {
    this(jobs, worker, documents, new IndexingJobDispatchTracker());
  }

  public ApiModels.IndexingJobResponse enqueueText(ApiModels.IngestRequest request, UUID workspaceId) {
    return enqueueText(request, workspaceId, "system");
  }

  public ApiModels.IndexingJobResponse enqueueText(
      ApiModels.IngestRequest request, UUID workspaceId, String submittedBy) {
    return enqueueText(request, workspaceId, submittedBy, null);
  }

  public ApiModels.IndexingJobResponse enqueueText(
      ApiModels.IngestRequest request, UUID workspaceId, String submittedBy, String idempotencyKey) {
    if (request.text() != null && request.text().length() > limits.extractedCharacters()) {
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
          "Text exceeds the " + limits.extractedCharacters()
              + " character limit. Split or shorten it, then submit it again.");
    }
    return tracing.span("indexing.enqueue", span -> {
      span.setAttribute("indexing.source_type", "text");
      try {
        String validatedKey = validateIdempotencyKey(idempotencyKey);
        IndexingJob job = jobs.create(workspaceId, request.source(), null, request.text(),
            submittedBy, tracing.captureTraceparent(), validatedKey);
        return enqueue(job);
      } catch (IdempotencyConflictException exception) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage(), exception);
      }
    });
  }

  public ApiModels.IndexingJobResponse enqueueS3(ApiModels.S3IngestRequest request, UUID workspaceId) {
    return enqueueS3(request, workspaceId, "system");
  }

  public ApiModels.IndexingJobResponse enqueueS3(
      ApiModels.S3IngestRequest request, UUID workspaceId, String submittedBy) {
    return enqueueS3(request, workspaceId, submittedBy, null);
  }

  public ApiModels.IndexingJobResponse enqueueS3(
      ApiModels.S3IngestRequest request, UUID workspaceId, String submittedBy, String idempotencyKey) {
    return tracing.span("indexing.enqueue", span -> {
      span.setAttribute("indexing.source_type", "object_storage");
      WorkspaceAccessService.requireObjectKey(request.key(), workspaceId);
      try {
        String validatedKey = validateIdempotencyKey(idempotencyKey);
        if (validatedKey != null) {
          var replay = jobs.findIdempotent(
              workspaceId, submittedBy, validatedKey, request.key(), request.key(), null);
          if (replay.isPresent()) {
            return enqueue(replay.get());
          }
        }
        IndexingJob job = jobs.createForStoredObject(workspaceId, request.key(), submittedBy,
            tracing.captureTraceparent(), validatedKey, () -> documents.validateIndexableSize(request.key()));
        return enqueue(job);
      } catch (IdempotencyConflictException exception) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage(), exception);
      }
    });
  }

  public ApiModels.IndexingJobResponse enqueueReembed(UUID workspaceId) {
    return tracing.span("indexing.enqueue", span -> {
      span.setAttribute("indexing.source_type", "reembedding");
      return enqueue(jobs.createReembed(workspaceId, tracing.captureTraceparent()));
    });
  }

  public ApiModels.IndexingJobResponse get(UUID id, UUID workspaceId) {
    return jobs.get(id, workspaceId).map(IndexingJobService::toResponse)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
  }

  public ApiModels.IndexingJobResponse approve(UUID id, UUID workspaceId, String reviewer) {
    IndexingJob job = jobs.get(id, workspaceId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    return tracing.withParent(job.traceparent(), () -> tracing.span("indexing.approval", span -> {
      span.setAttribute("indexing.action", "approve");
      span.setAttribute("indexing.job_id", id.toString());
      if (!jobs.approve(id, workspaceId, reviewer)) {
        throw notAwaitingApproval(id, workspaceId);
      }
      schedule(id);
      return get(id, workspaceId);
    }));
  }

  public ApiModels.IndexingJobResponse reject(UUID id, UUID workspaceId, String reviewer) {
    IndexingJob job = jobs.get(id, workspaceId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    return tracing.withParent(job.traceparent(), () -> tracing.span("indexing.approval", span -> {
      span.setAttribute("indexing.action", "reject");
      span.setAttribute("indexing.job_id", id.toString());
      if (!jobs.reject(id, workspaceId, reviewer)) {
        throw notAwaitingApproval(id, workspaceId);
      }
      if (approvedTextObjects != null && job.contentRef() != null) {
        try {
          approvedTextObjects.delete(job.contentRef());
        } catch (RuntimeException exception) {
          logger.warn("Rejected document content cleanup for job {} failed ({})",
              id, exception.getClass().getSimpleName());
        }
      }
      return get(id, workspaceId);
    }));
  }

  private com.begics.rag.failure.ApprovalConflictException notAwaitingApproval(UUID id, UUID workspaceId) {
    IndexingJob current = jobs.get(id, workspaceId).orElse(null);
    return new com.begics.rag.failure.ApprovalConflictException("This job is not awaiting approval",
        current == null ? null : current.status(), current == null ? null : current.reviewedBy());
  }

  public java.util.List<ApiModels.IndexingJobResponse> recent(UUID workspaceId) {
    return jobs.recent(workspaceId).stream().map(IndexingJobService::toResponse).toList();
  }

  public ApiModels.IndexingJobResponse cancel(UUID id, UUID workspaceId) {
    IndexingJob job = jobs.get(id, workspaceId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    if ("CANCELLED".equals(job.status())) return toResponse(job);
    if (!jobs.cancel(id, workspaceId)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "This job cannot be stopped: it has finished or is already saving to the index.");
    }
    logger.info("File processing stopped for job {} in workspace {}", id, workspaceId);
    if (approvedTextObjects != null) {
      for (String reference : new String[] {job.contentRef(), job.chunksRef()}) {
        if (reference != null) {
          try {
            approvedTextObjects.delete(reference);
          } catch (RuntimeException exception) {
            logger.warn("Cancelled content cleanup for job {} failed ({})", id, exception.getClass().getSimpleName());
          }
        }
      }
    }
    return get(id, workspaceId);
  }

  public void recoverPendingJobs() {
    jobs.recoverExpiredLeases();
    recoveryComplete = true;
    dispatchQueuedJobs();
  }

  /** Reclaims jobs whose processing instance stopped renewing its lease (crash or rolling restart). */
  @Scheduled(fixedDelayString = "${rag.indexing.lease-recovery-interval:30s}",
      initialDelayString = "${rag.indexing.lease-recovery-interval:30s}")
  public void recoverExpiredLeases() {
    if (!recoveryComplete) {
      return;
    }
    int recovered = jobs.recoverExpiredLeases();
    if (recovered > 0) {
      logger.warn("Recovered {} indexing job(s) with expired leases", recovered);
    }
  }

  private java.util.function.BooleanSupplier paused = () -> false;

  /** The operator's kill switch: while the service is suspended, queued jobs wait. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void pauseWhenSuspended(com.begics.rag.operating.OperatingModeStore modes) {
    this.paused = modes::indexingPaused;
  }

  void pauseWhen(java.util.function.BooleanSupplier paused) {
    this.paused = paused;
  }

  @Scheduled(fixedDelay = 1000)
  public void retryQueuedJobs() {
    if (recoveryComplete && !paused.getAsBoolean()) {
      dispatchQueuedJobs();
    }
  }

  public void dispatchQueuedJobs() {
    while (true) {
      var page = jobs.queuedPage(dispatchTracker.scheduledIds(), DISPATCH_PAGE_SIZE);
      for (UUID id : page) {
        if (!schedule(id, false)) {
          return;
        }
      }
      if (page.size() < DISPATCH_PAGE_SIZE) {
        return;
      }
    }
  }

  private ApiModels.IndexingJobResponse enqueue(IndexingJobStore.IndexingJob job) {
    schedule(job.id());
    return toResponse(job);
  }

  private void schedule(UUID id) {
    schedule(id, true);
  }

  private boolean schedule(UUID id, boolean failOnRejection) {
    return dispatchTracker.dispatch(id, () -> {
      try {
        worker.process(id);
        return true;
      } catch (RejectedExecutionException exception) {
        if (!failOnRejection) {
          return false;
        }
        String message = "Indexing queue is full; retry the request shortly.";
        if (!jobs.failQueued(id, message)) {
          throw exception;
        }
        throw new com.begics.rag.failure.CapacityExceededException(message, exception);
      }
    });
  }

  private static ApiModels.IndexingJobResponse toResponse(IndexingJobStore.IndexingJob job) {
    return new ApiModels.IndexingJobResponse(
        job.id(), job.source(), job.status(), job.stage().name(), job.chunks(), job.errorMessage(), job.jobType(),
        job.reviewFindings(), job.screenedAt(), job.submittedBy(),
        job.uploadedBy(), job.uploadedAt(), job.reviewedBy(), job.reviewedAt(),
        job.indexedDocumentId(), job.indexedAt(), job.attemptCount(), job.nextAttemptAt(),
        job.progressDone(), job.progressTotal(), job.stageElapsedMillis());
  }

  private static String validateIdempotencyKey(String key) {
    try {
      IdempotencyKeys.hash(key);
      return key;
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
    }
  }
}
