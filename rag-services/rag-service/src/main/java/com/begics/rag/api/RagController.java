package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.RagService;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class RagController {
  private final RagService service;
  private final WorkspaceAccessService workspaces;

  public RagController(RagService service, WorkspaceAccessService workspaces) {
    this.service = service;
    this.workspaces = workspaces;
  }

  @PostMapping("/query")
  public ApiModels.QueryResponse query(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.QueryRequest request) {
    return service.query(request, workspaces.resolve(authentication, workspace));
  }
}
