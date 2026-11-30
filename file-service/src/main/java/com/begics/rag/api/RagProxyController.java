package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.RagQueryClient;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@RestController
@ConditionalOnProperty(name = "app.file-service.enabled", havingValue = "true")
@RequestMapping("/api")
public class RagProxyController {
  private final RagQueryClient rag;
  private final WorkspaceAccessService workspaces;

  public RagProxyController(RagQueryClient rag, WorkspaceAccessService workspaces) {
    this.rag = rag;
    this.workspaces = workspaces;
  }

  @PostMapping("/query")
  public ApiModels.QueryResponse query(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.QueryRequest request) {
    return rag.query(request, workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/agent/query")
  public ApiModels.AgentQueryResponse agentQuery(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.AgentQueryRequest request) {
    return rag.agentQuery(request, workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/feedback")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void submitFeedback(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.AnswerFeedbackRequest request) {
    rag.submitFeedback(request, workspaces.resolve(authentication, workspace), authentication.getName());
  }

  @GetMapping("/feedback/summary")
  public ApiModels.AnswerFeedbackSummaryResponse feedbackSummary(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return rag.feedbackSummary(workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/self-improvement/cycle")
  public ApiModels.SelfImprovementCycleResponse runImprovementCycle(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return rag.runImprovementCycle(workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/self-improvement/knowledge-gaps")
  public List<ApiModels.KnowledgeGapResponse> knowledgeGaps(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "20") int limit) {
    return rag.knowledgeGaps(workspaces.resolve(authentication, workspace), limit);
  }

  @GetMapping("/self-improvement/retrieval-config")
  public ApiModels.RetrievalConfigResponse retrievalConfig(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return rag.retrievalConfig(workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/self-improvement/retrieval-config")
  public ApiModels.RetrievalConfigResponse updateRetrievalConfig(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.RetrievalConfigRequest request) {
    return rag.updateRetrievalConfig(request, workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/self-improvement/prompts")
  public List<ApiModels.PromptVersionResponse> prompts(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return rag.prompts(workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/self-improvement/prompts")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void addPrompt(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.PromptVersionRequest request) {
    rag.addPrompt(request, workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/self-improvement/prompts/promote")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void promotePrompt(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam String version) {
    rag.promotePrompt(version, workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/self-improvement/events")
  public List<ApiModels.ImprovementEventResponse> improvementEvents(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "50") int limit) {
    return rag.improvementEvents(workspaces.resolve(authentication, workspace), limit);
  }
}
