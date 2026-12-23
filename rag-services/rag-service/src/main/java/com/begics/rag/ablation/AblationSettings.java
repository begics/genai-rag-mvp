package com.begics.rag.ablation;

/**
 * Deployment-scoped switches for the paid pipeline ablation. Without an active arm every method returns the configured
 * value, so ordinary deployments are unchanged.
 */
public interface AblationSettings {
  boolean hypotheticalQueriesEnabled();

  boolean correctiveEnabled(boolean configuredDefault);

  boolean groundingRetryEnabled(boolean configuredDefault);

  /** Neighbouring passages added to each hit (0 = none). */
  default int neighbours(int configured) {
    return configured;
  }

  /** At most this many hits per document (0 = no cap). */
  default int maxPerDocument(int configured) {
    return configured;
  }

  /** Twice the passages for summary and comparison questions. */
  default boolean broadQuestions(boolean configured) {
    return configured;
  }

  /** The retry asks for supporting quotes first, then the answer (the retry-prompt variant). */
  default boolean quoteFirstRetry() {
    return false;
  }

  /** The difficulty router picks each question's preset when the request names none. */
  default boolean difficultyRouting(boolean configured) {
    return configured;
  }
}
