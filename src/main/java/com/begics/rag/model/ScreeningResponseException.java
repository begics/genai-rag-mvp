package com.begics.rag.model;

/**
 * Thrown when the AI provider returns a screening response that parses but fails
 * strict validation (invalid JSON, structure, category, evidence, or uncertainty).
 *
 * <p>Unlike a {@link org.springframework.web.server.ResponseStatusException} with a
 * {@code 5xx} status, this is <em>not</em> retryable: the provider produced a
 * well-formed but invalid result, so retrying the same request is unlikely to help
 * and would only delay a terminal failure. {@code IndexingJobWorker.isRetryable()}
 * treats this exception as non-retryable so the job fails immediately instead of
 * being retried to a dead-letter state.
 */
public class ScreeningResponseException extends RuntimeException {
  private final String field;

  public ScreeningResponseException(String field) {
    super("The AI provider returned document screening results that failed validation: invalid " + field);
    this.field = field;
  }

  /** The validated field that failed, e.g. {@code "evidence"} or {@code "structure"}. */
  public String field() {
    return field;
  }
}
