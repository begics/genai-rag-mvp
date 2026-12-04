package com.begics.rag.api;

import com.begics.rag.document.DocumentStatisticsService;
import com.begics.rag.document.DocumentStatisticsService.Statistics;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DocumentStatisticsController {
  private final DocumentStatisticsService statistics;
  private final WorkspaceAccessService workspaces;

  public DocumentStatisticsController(DocumentStatisticsService statistics, WorkspaceAccessService workspaces) {
    this.statistics = statistics;
    this.workspaces = workspaces;
  }

  @GetMapping("/api/documents/{id}/statistics")
  public Statistics get(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID id) {
    return statistics.get(workspaces.resolve(authentication, workspace), id);
  }
}
