package com.begics.rag.api;

import com.begics.rag.service.OpsMetricsService;
import com.begics.rag.service.WorkspaceAccessService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OpsMetricsController {
  private final OpsMetricsService metrics;
  private final WorkspaceAccessService workspaces;

  public OpsMetricsController(OpsMetricsService metrics, WorkspaceAccessService workspaces) {
    this.metrics = metrics;
    this.workspaces = workspaces;
  }

  @GetMapping("/api/ops/metrics")
  public OpsMetricsService.Metrics metrics(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "7") int days) {
    return metrics.metrics(workspaces.resolve(authentication, workspace), days);
  }
}
