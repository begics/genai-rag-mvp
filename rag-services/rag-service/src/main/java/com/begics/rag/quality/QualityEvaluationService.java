package com.begics.rag.quality;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class QualityEvaluationService {
  private static final Set<String> CONCERNS = Set.of(
      "NONE", "LOW_RELEVANCE", "UNSUPPORTED_CLAIMS", "CITATION_MISMATCH", "INSUFFICIENT_EVIDENCE", "OTHER");

  private final QualityEvaluationProperties properties;
  private final QualityEvaluationStore store;

  public QualityEvaluationService(QualityEvaluationProperties properties, QualityEvaluationStore store) {
    this.properties = properties;
    this.store = store;
  }

  public List<ClaimedEvaluation> claimBatch() {
    if (!properties.enabled()) {
      return List.of();
    }
    return store.claimBatch(properties.allowedWorkspaceIds(), properties.samplePercent(),
        properties.maxPerDay(), properties.batchSize());
  }

  public void complete(UUID diagnosticId, EvaluationResult result) {
    if (result.relevance() < 0 || result.relevance() > 4
        || result.groundedness() < 0 || result.groundedness() > 4
        || result.citationSupport() < 0 || result.citationSupport() > 4
        || !CONCERNS.contains(result.concern())
        || result.inputTokens() != null && result.inputTokens() < 0
        || result.outputTokens() != null && result.outputTokens() < 0
        || result.model() == null || result.model().isBlank() || result.model().length() > 160) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid quality assessment");
    }
    store.complete(diagnosticId, result);
  }

  public void fail(UUID diagnosticId) {
    store.fail(diagnosticId);
  }

  public record ClaimedEvaluation(UUID diagnosticId, String detail) {}
  public record EvaluationResult(int relevance, int groundedness, int citationSupport,
                                String concern, Integer inputTokens, Integer outputTokens,
                                String model) {}
}