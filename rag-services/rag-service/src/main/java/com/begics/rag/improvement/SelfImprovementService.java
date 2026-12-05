package com.begics.rag.improvement;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.store.ImprovementStore;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates one self-improvement cycle for a workspace:
 * classify unhelpful feedback, cluster knowledge gaps, and (subject to the
 * regression guardrail) tune retrieval parameters. Deterministic and
 * offline-safe; prompt promotion is intentionally left to an explicit,
 * verified action rather than auto-applied.
 */
@Service
public class SelfImprovementService {

  private static final int CLASSIFY_BATCH = 50;
  private static final int GAP_EVIDENCE_THRESHOLD = 3;

  private final ImprovementStore store;
  private final FailureModeClassifier classifier;
  private final KnowledgeGapDetector gapDetector;
  private final RetrievalTuner tuner;

  public SelfImprovementService(ImprovementStore store, FailureModeClassifier classifier,
      KnowledgeGapDetector gapDetector, RetrievalTuner tuner) {
    this.store = store;
    this.classifier = classifier;
    this.gapDetector = gapDetector;
    this.tuner = tuner;
  }

  @Transactional
  public ApiModels.SelfImprovementCycleResponse runCycle(UUID workspaceId) {
    List<ImprovementStore.UnhelpfulFeedback> feedback = store.unclassifiedFeedback(workspaceId, CLASSIFY_BATCH);
    Map<FailureMode, Integer> counts = new EnumMap<>(FailureMode.class);
    int gapsRecorded = 0;

    for (ImprovementStore.UnhelpfulFeedback item : feedback) {
      FailureModeClassifier.Classification c =
          classifier.classify(item.question(), item.answer(), item.comment());
      store.saveClassification(item.id(), workspaceId, c.mode(), c.confidence());
      counts.merge(c.mode(), 1, Integer::sum);
      if (c.mode() == FailureMode.KNOWLEDGE_GAP) {
        store.recordKnowledgeGap(workspaceId, gapDetector.topic(item.question()), item.question());
        gapsRecorded++;
      }
    }

    boolean retrievalTuned = false;
    int knowledgeGaps = counts.getOrDefault(FailureMode.KNOWLEDGE_GAP, 0);
    if (knowledgeGaps >= GAP_EVIDENCE_THRESHOLD) {
      RetrievalConfig current = store.retrievalConfigForUpdate(workspaceId);
      RetrievalConfig proposed = tuner.propose(current, FailureMode.KNOWLEDGE_GAP);
      if (!proposed.equals(current)) {
        store.saveRetrievalConfig(workspaceId, proposed);
        store.recordEvent(workspaceId, "RETRIEVAL_TUNED",
            retrievalChange(current, proposed));
        retrievalTuned = true;
      }
    }

    if (!feedback.isEmpty()) {
      store.recordEvent(workspaceId, "CYCLE_COMPLETED",
          "{\"classified\":" + feedback.size() + ",\"gapsRecorded\":" + gapsRecorded
              + ",\"retrievalTuned\":" + retrievalTuned + "}");
    }

    Map<String, Integer> modes = new LinkedHashMap<>();
    counts.forEach((mode, count) -> modes.put(mode.name(), count));
    return new ApiModels.SelfImprovementCycleResponse(
        feedback.size(), modes, gapsRecorded, retrievalTuned);
  }

  public List<ApiModels.KnowledgeGapResponse> knowledgeGaps(UUID workspaceId, int limit) {
    return store.topKnowledgeGaps(workspaceId, limit).stream()
        .map(g -> new ApiModels.KnowledgeGapResponse(
            g.topic(), g.representativeQuestion(), g.unhelpfulCount()))
        .toList();
  }

  public ApiModels.RetrievalConfigResponse retrievalConfig(UUID workspaceId) {
    RetrievalConfig config = store.retrievalConfig(workspaceId);
    return new ApiModels.RetrievalConfigResponse(config.maxResults(), config.candidateResults());
  }

  @Transactional
  public ApiModels.RetrievalConfigResponse updateRetrievalConfig(
      UUID workspaceId, ApiModels.RetrievalConfigRequest request) {
    RetrievalConfig config = new RetrievalConfig(request.maxResults(), request.candidateResults());
    RetrievalConfig current = store.retrievalConfigForUpdate(workspaceId);
    store.saveRetrievalConfig(workspaceId, config);
    store.recordEvent(workspaceId, "RETRIEVAL_CONFIG_SET", retrievalChange(current, config));
    return new ApiModels.RetrievalConfigResponse(config.maxResults(), config.candidateResults());
  }

  private static String retrievalChange(RetrievalConfig from, RetrievalConfig to) {
    return "{\"maxResults\":" + to.maxResults() + ",\"candidateResults\":" + to.candidateResults()
        + ",\"atomic\":true,\"from\":{\"maxResults\":" + from.maxResults()
        + ",\"candidateResults\":" + from.candidateResults()
        + "},\"to\":{\"maxResults\":" + to.maxResults()
        + ",\"candidateResults\":" + to.candidateResults() + "}}";
  }

  public List<ApiModels.ImprovementEventResponse> events(UUID workspaceId, int limit) {
    return store.improvementEvents(workspaceId, limit).stream()
        .map(e -> new ApiModels.ImprovementEventResponse(e.eventType(), e.detail(), e.createdAt()))
        .toList();
  }
}
