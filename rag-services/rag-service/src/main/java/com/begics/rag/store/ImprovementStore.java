package com.begics.rag.store;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence seam for the self-improvement loop: feedback classification,
 * knowledge-gap detection, prompt versioning, and retrieval tuning.
 */
public interface ImprovementStore {
  /** Unhelpful feedback rows not yet classified, oldest first. */
  List<UnhelpfulFeedback> unclassifiedFeedback(UUID workspaceId, int limit);

  void saveClassification(long feedbackId, UUID workspaceId, FailureMode mode, double confidence);

  /** Upsert a knowledge gap, incrementing its unhelpful count. */
  void recordKnowledgeGap(UUID workspaceId, String topic, String representativeQuestion);

  List<KnowledgeGap> topKnowledgeGaps(UUID workspaceId, int limit);

  void saveRetrievalRecommendation(
      UUID workspaceId, UUID id, RetrievalConfig current, RetrievalConfig proposed);

  List<RetrievalRecommendation> retrievalRecommendations(UUID workspaceId, int limit);

  Optional<RetrievalRecommendation> retrievalRecommendationForUpdate(UUID workspaceId, UUID id);

  void decideRetrievalRecommendation(UUID workspaceId, UUID id, String decision, String actor);

  RetrievalConfig retrievalConfig(UUID workspaceId);

  /** Read the uncached configuration while serializing workspace changes in the current transaction. */
  RetrievalConfig retrievalConfigForUpdate(UUID workspaceId);

  void saveRetrievalConfig(UUID workspaceId, RetrievalConfig config);

  String activePrompt(UUID workspaceId);

  Optional<PromptVersion> promptVersion(UUID workspaceId, String version);

  void savePrompt(UUID workspaceId, String version, String instruction, String status);

  /** Serialize changes to workspace settings until the current transaction completes. */
  void lockWorkspace(UUID workspaceId);

  /** Atomically retire the active prompt, activate the given version, and record the promotion. */
  void promotePrompt(UUID workspaceId, String version);

  List<PromptVersion> promptVersions(UUID workspaceId);

  List<ImprovementEvent> improvementEvents(UUID workspaceId, int limit);

  long classifiedFeedbackCount(UUID workspaceId);

  void recordEvent(UUID workspaceId, String eventType, String detailJson);

  record UnhelpfulFeedback(long id, String question, String answer, String comment) {}

  record KnowledgeGap(String topic, String representativeQuestion, int unhelpfulCount) {}

  record RetrievalRecommendation(
      UUID id, RetrievalConfig current, RetrievalConfig proposed, String status,
      java.time.Instant createdAt, java.time.Instant decidedAt, String decidedBy) {}

  record PromptVersion(String version, String instruction, String status) {}

  record ImprovementEvent(String eventType, String detail, java.time.Instant createdAt) {}
}
