package com.begics.rag.internal;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.InternalRagApi;
import com.begics.rag.service.AgentService;
import com.begics.rag.service.AnswerFeedbackService;
import com.begics.rag.service.PromptVersionService;
import com.begics.rag.service.RagService;
import com.begics.rag.service.SelfImprovementService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@RestController
@ConditionalOnProperty(name = "app.internal-service.enabled", havingValue = "true")
@RequestMapping("/internal/rag")
public class InternalRagController {
  private final RagService rag;
  private final AgentService agent;
  private final AnswerFeedbackService feedback;
  private final SelfImprovementService selfImprovement;
  private final PromptVersionService promptVersions;

  public InternalRagController(RagService rag, AgentService agent,
      AnswerFeedbackService feedback, SelfImprovementService selfImprovement,
      PromptVersionService promptVersions) {
    this.rag = rag;
    this.agent = agent;
    this.feedback = feedback;
    this.selfImprovement = selfImprovement;
    this.promptVersions = promptVersions;
  }

  @PostMapping("/query")
  public ApiModels.QueryResponse query(@Valid @RequestBody InternalRagApi.QueryRequest request) {
    return rag.query(request.request(), request.workspaceId());
  }

  @PostMapping("/agent/query")
  public ApiModels.AgentQueryResponse agentQuery(
      @Valid @RequestBody InternalRagApi.AgentQueryRequest request) {
    return agent.query(request.request(), request.workspaceId());
  }

  @PostMapping("/feedback")
  public void submitFeedback(@Valid @RequestBody InternalRagApi.FeedbackRequest request) {
    feedback.save(request.request(), request.workspaceId(), request.caller());
  }

  @PostMapping("/feedback/summary")
  public ApiModels.AnswerFeedbackSummaryResponse feedbackSummary(
      @RequestBody InternalRagApi.WorkspaceRequest request) {
    return feedback.summary(request.workspaceId());
  }

  @PostMapping("/improvement/cycle")
  public ApiModels.SelfImprovementCycleResponse runImprovementCycle(
      @RequestBody InternalRagApi.WorkspaceRequest request) {
    return selfImprovement.runCycle(request.workspaceId());
  }

  @PostMapping("/improvement/knowledge-gaps")
  public List<ApiModels.KnowledgeGapResponse> knowledgeGaps(
      @RequestBody InternalRagApi.WorkspaceLimitRequest request) {
    return selfImprovement.knowledgeGaps(request.workspaceId(), request.limit());
  }

  @PostMapping("/improvement/retrieval-config")
  public ApiModels.RetrievalConfigResponse retrievalConfig(
      @RequestBody InternalRagApi.WorkspaceRequest request) {
    return selfImprovement.retrievalConfig(request.workspaceId());
  }

  @PostMapping("/improvement/retrieval-config/update")
  public ApiModels.RetrievalConfigResponse updateRetrievalConfig(
      @Valid @RequestBody InternalRagApi.RetrievalConfigUpdateRequest request) {
    return selfImprovement.updateRetrievalConfig(request.workspaceId(), request.request());
  }

  @PostMapping("/improvement/prompts")
  public List<ApiModels.PromptVersionResponse> prompts(
      @RequestBody InternalRagApi.WorkspaceRequest request) {
    return promptVersions.list(request.workspaceId());
  }

  @PostMapping("/improvement/prompts/add")
  public void addPrompt(@Valid @RequestBody InternalRagApi.PromptVersionAddRequest request) {
    promptVersions.addChallenger(request.workspaceId(), request.request().version(), request.request().instruction());
  }

  @PostMapping("/improvement/prompts/promote")
  public void promotePrompt(@RequestBody InternalRagApi.PromptVersionPromoteRequest request) {
    promptVersions.promote(request.workspaceId(), request.version());
  }

  @PostMapping("/improvement/events")
  public List<ApiModels.ImprovementEventResponse> improvementEvents(
      @RequestBody InternalRagApi.WorkspaceLimitRequest request) {
    return selfImprovement.events(request.workspaceId(), request.limit());
  }
}
