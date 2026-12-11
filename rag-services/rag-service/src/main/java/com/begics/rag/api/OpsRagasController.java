package com.begics.rag.api;

import com.begics.rag.quality.RagasEvaluationService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/ops/ragas")
public class OpsRagasController {
  private final RagasEvaluationService evaluations;
  private final WorkspaceAccessService workspaces;

  public OpsRagasController(RagasEvaluationService evaluations, WorkspaceAccessService workspaces) {
    this.evaluations = evaluations;
    this.workspaces = workspaces;
  }

  @GetMapping("/jobs")
  public JsonNode jobs(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return evaluations.list(workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/jobs/{jobId}")
  public JsonNode job(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID jobId) {
    return evaluations.get(workspaces.resolve(authentication, workspace), jobId);
  }

  @PostMapping("/jobs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public JsonNode start(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestBody RagasEvaluationService.StartRequest request) {
    return evaluations.start(workspaces.resolve(authentication, workspace), request);
  }
}
