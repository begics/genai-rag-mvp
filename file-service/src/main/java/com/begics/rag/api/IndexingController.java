package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.IndexingJobService;
import com.begics.rag.service.InvoiceExtractionService;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@RestController
@ConditionalOnProperty(name = "app.file-service.enabled", havingValue = "true")
@RequestMapping("/api")
public class IndexingController {
  private final IndexingJobService jobs;
  private final InvoiceExtractionService invoices;
  private final WorkspaceAccessService workspaces;

  public IndexingController(
      IndexingJobService jobs, InvoiceExtractionService invoices, WorkspaceAccessService workspaces) {
    this.jobs = jobs;
    this.invoices = invoices;
    this.workspaces = workspaces;
  }

  @PostMapping("/documents")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiModels.IndexingJobResponse ingest(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @Valid @RequestBody ApiModels.IngestRequest request) {
    return jobs.enqueueText(
        request, workspaces.resolve(authentication, workspace), authentication.getName(), idempotencyKey);
  }

  @PostMapping("/documents/s3")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiModels.IndexingJobResponse ingestFromS3(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @Valid @RequestBody ApiModels.S3IngestRequest request) {
    return jobs.enqueueS3(request, workspaces.resolve(authentication, workspace),
        authentication.getName(), idempotencyKey);
  }

  @PostMapping("/indexing-jobs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiModels.IndexingJobResponse enqueueText(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @Valid @RequestBody ApiModels.IngestRequest request) {
    return jobs.enqueueText(
        request, workspaces.resolve(authentication, workspace), authentication.getName(), idempotencyKey);
  }

  @PostMapping("/indexing-jobs/s3")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiModels.IndexingJobResponse enqueueS3(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @Valid @RequestBody ApiModels.S3IngestRequest request) {
    return jobs.enqueueS3(
        request, workspaces.resolve(authentication, workspace), authentication.getName(), idempotencyKey);
  }

  @GetMapping("/indexing-jobs")
  public List<ApiModels.IndexingJobResponse> list(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return jobs.recent(workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/indexing-jobs/{id}")
  public ApiModels.IndexingJobResponse get(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace, @PathVariable UUID id) {
    return jobs.get(id, workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/indexing-jobs/{id}/approve")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiModels.IndexingJobResponse approve(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace, @PathVariable UUID id) {
    return jobs.approve(id, workspaces.resolve(authentication, workspace), authentication.getName());
  }

  @PostMapping("/indexing-jobs/{id}/reject")
  public ApiModels.IndexingJobResponse reject(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace, @PathVariable UUID id) {
    return jobs.reject(id, workspaces.resolve(authentication, workspace), authentication.getName());
  }

  @PostMapping("/documents/reindex-embeddings")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiModels.IndexingJobResponse reindex(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return jobs.enqueueReembed(workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/documents/extract-invoice")
  public ApiModels.InvoiceExtractionResponse extractInvoice(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.InvoiceExtractionRequest request) {
    return invoices.extract(request.key(), workspaces.resolve(authentication, workspace));
  }
}
