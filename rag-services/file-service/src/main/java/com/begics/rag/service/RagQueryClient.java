package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.InternalRagApi;
import com.begics.rag.http.InternalRestClients;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class RagQueryClient {
  private final RestClient client;
  private final String authorization;

  @Autowired
  public RagQueryClient(
      RestClient.Builder builder,
      @Value("${app.rag.internal-url:http://rag-service:8080}") String ragInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken,
      @Value("${app.internal-client.connect-timeout-ms:3000}") long connectTimeoutMs,
      @Value("${app.internal-client.query-read-timeout-ms:600000}") long readTimeoutMs) {
    this(InternalRestClients.cloneBuilder(
        builder, Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs)),
        ragInternalUrl, serviceToken);
  }

  public RagQueryClient(
      RestClient.Builder builder,
      String ragInternalUrl,
      String serviceToken) {
    if (serviceToken.isBlank()) {
      throw new IllegalStateException("RAG_INTERNAL_SERVICE_TOKEN is required for RAG queries");
    }
    this.client = builder.clone().baseUrl(ragInternalUrl).build();
    this.authorization = "Bearer " + serviceToken;
  }

  public ApiModels.QueryResponse query(ApiModels.QueryRequest request, UUID workspaceId) {
    return post("/internal/rag/query", new InternalRagApi.QueryRequest(request, workspaceId),
        ApiModels.QueryResponse.class);
  }

  public ApiModels.AgentQueryResponse agentQuery(ApiModels.AgentQueryRequest request, UUID workspaceId) {
    return post("/internal/rag/agent/query", new InternalRagApi.AgentQueryRequest(request, workspaceId),
        ApiModels.AgentQueryResponse.class);
  }

  public void submitFeedback(ApiModels.AnswerFeedbackRequest request, UUID workspaceId, String caller) {
    postNoContent("/internal/rag/feedback", new InternalRagApi.FeedbackRequest(request, workspaceId, caller));
  }

  public ApiModels.AnswerFeedbackSummaryResponse feedbackSummary(UUID workspaceId) {
    return post("/internal/rag/feedback/summary", new InternalRagApi.WorkspaceRequest(workspaceId),
        ApiModels.AnswerFeedbackSummaryResponse.class);
  }

  public ApiModels.SelfImprovementCycleResponse runImprovementCycle(UUID workspaceId) {
    return post("/internal/rag/improvement/cycle", new InternalRagApi.WorkspaceRequest(workspaceId),
        ApiModels.SelfImprovementCycleResponse.class);
  }

  public List<ApiModels.KnowledgeGapResponse> knowledgeGaps(UUID workspaceId, int limit) {
    return postList("/internal/rag/improvement/knowledge-gaps",
        new InternalRagApi.WorkspaceLimitRequest(workspaceId, limit));
  }

  public ApiModels.RetrievalConfigResponse retrievalConfig(UUID workspaceId) {
    return post("/internal/rag/improvement/retrieval-config", new InternalRagApi.WorkspaceRequest(workspaceId),
        ApiModels.RetrievalConfigResponse.class);
  }

  public ApiModels.RetrievalConfigResponse updateRetrievalConfig(
      ApiModels.RetrievalConfigRequest request, UUID workspaceId) {
    return post("/internal/rag/improvement/retrieval-config/update",
        new InternalRagApi.RetrievalConfigUpdateRequest(workspaceId, request),
        ApiModels.RetrievalConfigResponse.class);
  }

  public List<ApiModels.PromptVersionResponse> prompts(UUID workspaceId) {
    return postList("/internal/rag/improvement/prompts", new InternalRagApi.WorkspaceRequest(workspaceId));
  }

  public void addPrompt(ApiModels.PromptVersionRequest request, UUID workspaceId) {
    postNoContent("/internal/rag/improvement/prompts/add",
        new InternalRagApi.PromptVersionAddRequest(workspaceId, request));
  }

  public void promotePrompt(String version, UUID workspaceId) {
    postNoContent("/internal/rag/improvement/prompts/promote",
        new InternalRagApi.PromptVersionPromoteRequest(workspaceId, version));
  }

  public List<ApiModels.ImprovementEventResponse> improvementEvents(UUID workspaceId, int limit) {
    return postList("/internal/rag/improvement/events", new InternalRagApi.WorkspaceLimitRequest(workspaceId, limit));
  }

  private <T> T post(String path, Object request, Class<T> responseType) {
    T response = client.post().uri(path)
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .body(request)
        .retrieve()
        .body(responseType);
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty response for " + path);
    }
    return response;
  }

  private <T> List<T> postList(String path, Object request) {
    List<T> response = client.post().uri(path)
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .body(request)
        .retrieve()
        .body(new org.springframework.core.ParameterizedTypeReference<>() {});
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty response for " + path);
    }
    return response;
  }

  private void postNoContent(String path, Object request) {
    client.post().uri(path)
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .body(request)
        .retrieve()
        .toBodilessEntity();
  }
}
