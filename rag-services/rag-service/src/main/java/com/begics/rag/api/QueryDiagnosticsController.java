package com.begics.rag.api;

import com.begics.rag.service.FollowUpSuggestions;
import com.begics.rag.service.QueryDiagnosticsService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
public class QueryDiagnosticsController {
  private final QueryDiagnosticsService diagnostics;
  private final WorkspaceAccessService workspaces;
  private final FollowUpSuggestions suggestions;

  public QueryDiagnosticsController(QueryDiagnosticsService diagnostics, WorkspaceAccessService workspaces,
      FollowUpSuggestions suggestions) {
    this.suggestions = suggestions;
    this.diagnostics = diagnostics;
    this.workspaces = workspaces;
  }

  @GetMapping("/api/query-diagnostics/{id}")
  public JsonNode find(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID id) {
    return diagnostics.find(workspaces.resolve(authentication, workspace), id);
  }

  public record FollowUps(List<String> questions) {}

  /**
   * Suggests up to three next questions for a recorded answer, when the reader asks for them. The question and answer
   * come from the record, so a caller cannot have other text processed. Empty when there is nothing to suggest.
   */
  @PostMapping("/api/query-diagnostics/{id}/follow-ups")
  public FollowUps followUps(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID id) {
    var answered = diagnostics.answered(workspaces.resolve(authentication, workspace), id);
    return new FollowUps(suggestions.suggest(answered.question(), answered.response().answer(),
        answered.response().sources(), answered.response().executionMetadata()));
  }
}
