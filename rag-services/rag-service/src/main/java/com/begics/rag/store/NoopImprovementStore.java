package com.begics.rag.store;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * No-op {@link ImprovementStore} used by test-only constructors and contexts
 * where the self-improvement loop is disabled. All reads return safe defaults
 * and all writes are discarded.
 */
public final class NoopImprovementStore implements ImprovementStore {

  @Override
  public List<UnhelpfulFeedback> unclassifiedFeedback(UUID workspaceId, int limit) {
    return List.of();
  }

  @Override
  public void saveClassification(long feedbackId, UUID workspaceId, FailureMode mode, double confidence) {
  }

  @Override
  public void recordKnowledgeGap(UUID workspaceId, String topic, String exampleQuestion) {
  }

  @Override
  public List<KnowledgeGap> topKnowledgeGaps(UUID workspaceId, int limit) {
    return List.of();
  }

  @Override
  public void saveRetrievalRecommendation(UUID workspaceId, UUID id, RetrievalConfig current, RetrievalConfig proposed) {
  }

  @Override
  public List<RetrievalRecommendation> retrievalRecommendations(UUID workspaceId, int limit) {
    return List.of();
  }

  @Override
  public Optional<RetrievalRecommendation> retrievalRecommendationForUpdate(UUID workspaceId, UUID id) {
    return Optional.empty();
  }

  @Override
  public void decideRetrievalRecommendation(UUID workspaceId, UUID id, String decision, String actor) {
  }

  @Override
  public RetrievalConfig retrievalConfig(UUID workspaceId) {
    return RetrievalConfig.defaults();
  }

  @Override
  public RetrievalConfig retrievalConfigForUpdate(UUID workspaceId) {
    return RetrievalConfig.defaults();
  }

  @Override
  public void saveRetrievalConfig(UUID workspaceId, RetrievalConfig config) {
  }

  @Override
  public String activePrompt(UUID workspaceId) {
    return null;
  }

  @Override
  public Optional<PromptVersion> promptVersion(UUID workspaceId, String version) {
    return Optional.empty();
  }

  @Override
  public void savePrompt(UUID workspaceId, String version, String instruction, String status) {
  }

  @Override
  public void lockWorkspace(UUID workspaceId) {
  }

  @Override
  public void promotePrompt(UUID workspaceId, String version) {
  }

  @Override
  public List<PromptVersion> promptVersions(UUID workspaceId) {
    return List.of();
  }

  @Override
  public List<ImprovementEvent> improvementEvents(UUID workspaceId, int limit) {
    return List.of();
  }

  @Override
  public long classifiedFeedbackCount(UUID workspaceId) {
    return 0;
  }

  @Override
  public void recordEvent(UUID workspaceId, String eventType, String detailJson) {
  }
}
