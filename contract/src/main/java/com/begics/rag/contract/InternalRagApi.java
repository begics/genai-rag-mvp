package com.begics.rag.contract;

import java.util.UUID;

public final class InternalRagApi {
  private InternalRagApi() {}

  public record QueryRequest(ApiModels.QueryRequest request, UUID workspaceId) {}

  public record AgentQueryRequest(ApiModels.AgentQueryRequest request, UUID workspaceId) {}

  public record WorkspaceRequest(UUID workspaceId) {}

  public record FeedbackRequest(ApiModels.AnswerFeedbackRequest request, UUID workspaceId, String caller) {}

  public record WorkspaceLimitRequest(UUID workspaceId, int limit) {}

  public record RetrievalConfigUpdateRequest(UUID workspaceId, ApiModels.RetrievalConfigRequest request) {}

  public record PromptVersionAddRequest(UUID workspaceId, ApiModels.PromptVersionRequest request) {}

  public record PromptVersionPromoteRequest(UUID workspaceId, String version) {}
}
