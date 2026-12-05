package com.begics.rag.api;

import com.begics.rag.service.QueryDiagnosticsService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
public class QueryDiagnosticsController {
  private final QueryDiagnosticsService diagnostics;
  private final WorkspaceAccessService workspaces;

  public QueryDiagnosticsController(QueryDiagnosticsService diagnostics, WorkspaceAccessService workspaces) {
    this.diagnostics = diagnostics;
    this.workspaces = workspaces;
  }

  @GetMapping("/api/query-diagnostics/{id}")
  public JsonNode find(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID id) {
    return diagnostics.find(workspaces.resolve(authentication, workspace), id);
  }
}
