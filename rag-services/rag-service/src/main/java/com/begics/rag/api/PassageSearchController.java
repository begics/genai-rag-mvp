package com.begics.rag.api;

import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.service.WorkspaceSearchService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Finds passages inside the searchable files of the caller's workspace, without writing an answer. POST, so the search
 * words stay out of URLs and access logs.
 */
@RestController
public class PassageSearchController {
  private static final int RESULTS = 10;

  private final WorkspaceSearchService search;
  private final WorkspaceAccessService workspaces;

  public PassageSearchController(WorkspaceSearchService search, WorkspaceAccessService workspaces) {
    this.search = search;
    this.workspaces = workspaces;
  }

  public record SearchRequest(@NotBlank @Size(max = 2_000) String query) {}

  public record SearchResponse(List<WorkspaceSearchService.Hit> results) {}

  @PostMapping("/api/search")
  public SearchResponse search(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody SearchRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return new SearchResponse(search.search(workspaceId, request.query().strip(), RESULTS));
  }
}
