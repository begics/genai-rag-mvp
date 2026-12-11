package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.improvement.PromptVersionService;
import com.begics.rag.improvement.SelfImprovementService;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/self-improvement")
public class SelfImprovementController {
  private final SelfImprovementService selfImprovement;
  private final PromptVersionService promptVersions;
  private final WorkspaceAccessService workspaces;

  public SelfImprovementController(SelfImprovementService selfImprovement,
      PromptVersionService promptVersions, WorkspaceAccessService workspaces) {
    this.selfImprovement = selfImprovement;
    this.promptVersions = promptVersions;
    this.workspaces = workspaces;
  }

  @PostMapping("/cycle")
  public ApiModels.SelfImprovementCycleResponse runCycle(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return selfImprovement.runCycle(workspaces.resolve(authentication, workspace));
  }

  @GetMapping("/knowledge-gaps")
  public List<ApiModels.KnowledgeGapResponse> knowledgeGaps(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "20") int limit) {
    return selfImprovement.knowledgeGaps(workspaces.resolve(authentication, workspace), limit);
  }

  @GetMapping("/retrieval-config")
  public ApiModels.RetrievalConfigResponse retrievalConfig(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return selfImprovement.retrievalConfig(workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/retrieval-config")
  public ApiModels.RetrievalConfigResponse updateRetrievalConfig(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.RetrievalConfigRequest request) {
    return selfImprovement.updateRetrievalConfig(workspaces.resolve(authentication, workspace), request);
  }

  @GetMapping("/retrieval-recommendations")
  public List<ApiModels.RetrievalRecommendationResponse> retrievalRecommendations(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "20") int limit) {
    return selfImprovement.retrievalRecommendations(workspaces.resolve(authentication, workspace), limit);
  }

  @PostMapping("/retrieval-recommendations/{recommendationId}/decision")
  public ApiModels.RetrievalRecommendationResponse decideRetrievalRecommendation(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @PathVariable UUID recommendationId,
      @Valid @RequestBody ApiModels.RetrievalRecommendationDecisionRequest request) {
    return selfImprovement.decideRetrievalRecommendation(
        workspaces.resolve(authentication, workspace), recommendationId, request, authentication.getName());
  }

  @GetMapping("/prompts")
  public List<ApiModels.PromptVersionResponse> prompts(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return promptVersions.list(workspaces.resolve(authentication, workspace));
  }

  @PostMapping("/prompts/register")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void registerPrompt(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.PromptVersionRequest request) {
    promptVersions.register(workspaces.resolve(authentication, workspace), request.version(), request.instruction());
  }

  @PostMapping("/prompts")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void addPrompt(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.PromptVersionRequest request) {
    promptVersions.addChallenger(workspaces.resolve(authentication, workspace),
        request.version(), request.instruction());
  }

  @PostMapping("/prompts/promote")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void promotePrompt(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam String version) {
    promptVersions.promote(workspaces.resolve(authentication, workspace), version);
  }

  @GetMapping("/events")
  public List<ApiModels.ImprovementEventResponse> events(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "50") int limit) {
    return selfImprovement.events(workspaces.resolve(authentication, workspace), limit);
  }
}
