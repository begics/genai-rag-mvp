package com.begics.rag.api;

import com.begics.rag.quality.EvaluationCollectorService;
import com.begics.rag.quality.EvaluationDatasetCatalog;
import com.begics.rag.quality.EvaluationRunStore;
import com.begics.rag.service.WorkspaceAccessService;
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
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ops/evaluations")
public class OpsEvaluationController {
  private final EvaluationCollectorService evaluations;
  private final WorkspaceAccessService workspaces;

  public OpsEvaluationController(
      EvaluationCollectorService evaluations, WorkspaceAccessService workspaces) {
    this.evaluations = evaluations;
    this.workspaces = workspaces;
  }

  @GetMapping("/datasets")
  public List<EvaluationDatasetCatalog.DatasetSummary> datasets() {
    return evaluations.datasets();
  }

  @GetMapping
  public List<EvaluationRunStore.RunSummary> runs(
      Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return evaluations.list(workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/{runId}")
  public EvaluationRunStore.RunSummary run(
      Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID runId) {
    try {
      return evaluations.get(workspaces.resolve(authentication, workspace), runId);
    } catch (java.util.NoSuchElementException exception) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Evaluation run not found", exception);
    }
  }

  @PostMapping
  @ResponseStatus(HttpStatus.ACCEPTED)
  public EvaluationRunStore.RunSummary start(
      Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestBody StartRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    try {
      return evaluations.start(authentication.getName(), workspaceId, request.dataset(),
          request.paidRunConfirmed());
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
    }
  }

  public record StartRequest(String dataset, boolean paidRunConfirmed) {}
}
