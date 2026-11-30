package com.begics.rag.domain;

/**
 * Tunable retrieval parameters for a workspace. These are the knobs the
 * self-improvement loop adjusts in response to feedback, subject to the
 * regression guardrail.
 */
public record RetrievalConfig(int maxResults, int candidateResults) {
  public static final int DEFAULT_MAX_RESULTS = 5;
  public static final int DEFAULT_CANDIDATE_RESULTS = 20;
  public static final int MIN_MAX_RESULTS = 1;
  public static final int MAX_MAX_RESULTS = 20;
  public static final int MIN_CANDIDATE_RESULTS = 5;
  public static final int MAX_CANDIDATE_RESULTS = 100;

  public RetrievalConfig {
    if (maxResults < MIN_MAX_RESULTS || maxResults > MAX_MAX_RESULTS) {
      throw new IllegalArgumentException(
          "maxResults must be between " + MIN_MAX_RESULTS + " and " + MAX_MAX_RESULTS);
    }
    if (candidateResults < MIN_CANDIDATE_RESULTS || candidateResults > MAX_CANDIDATE_RESULTS) {
      throw new IllegalArgumentException(
          "candidateResults must be between " + MIN_CANDIDATE_RESULTS + " and " + MAX_CANDIDATE_RESULTS);
    }
    if (candidateResults < maxResults) {
      throw new IllegalArgumentException("candidateResults must be >= maxResults");
    }
  }

  public static RetrievalConfig defaults() {
    return new RetrievalConfig(DEFAULT_MAX_RESULTS, DEFAULT_CANDIDATE_RESULTS);
  }
}
