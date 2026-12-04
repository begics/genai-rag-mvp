package com.begics.rag.improvement;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import org.springframework.stereotype.Component;

/**
 * Proposes retrieval-parameter adjustments from observed failure modes.
 * Pure and deterministic: given the current config and a failure mode, it
 * returns the next config (or the same config when no change is warranted).
 * The regression guardrail is applied by the orchestrator before promotion.
 */
@Component
public class RetrievalTuner {

  public RetrievalConfig propose(RetrievalConfig current, FailureMode mode) {
    return switch (mode) {
      case KNOWLEDGE_GAP -> new RetrievalConfig(
          Math.min(current.maxResults() + 1, RetrievalConfig.MAX_MAX_RESULTS),
          Math.min(current.candidateResults() + 10, RetrievalConfig.MAX_CANDIDATE_RESULTS));
      case HALLUCINATION -> new RetrievalConfig(
          Math.max(current.maxResults() - 1, RetrievalConfig.MIN_MAX_RESULTS),
          current.candidateResults());
      case PRESENTATION, OUT_OF_SCOPE, UNCLASSIFIED -> current;
    };
  }
}
