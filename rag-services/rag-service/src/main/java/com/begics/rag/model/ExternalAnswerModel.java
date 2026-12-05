package com.begics.rag.model;

import java.net.URI;
import org.springframework.core.env.Environment;

/**
 * Optional OpenAI-compatible endpoint for a stronger answer model, called through Spring AI like
 * Infomaniak. It only answers questions; embeddings, reranking, planning, screening and grounding
 * checks stay on Infomaniak. Its calls have no CHF price, so they count as unpriced in cost reports.
 */
record ExternalAnswerModel(String baseUrl, String apiKey, String model) {
  static final String ID_PREFIX = "external/";

  ExternalAnswerModel {
    URI uri;
    try {
      uri = URI.create(baseUrl);
    } catch (IllegalArgumentException exception) {
      throw new IllegalStateException("RAG_EXTERNAL_ANSWER_BASE_URL must be an https URL", exception);
    }
    if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
        || uri.getQuery() != null || uri.getFragment() != null) {
      throw new IllegalStateException("RAG_EXTERNAL_ANSWER_BASE_URL must be an https URL without credentials");
    }
    if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,150}")) {
      throw new IllegalStateException("RAG_EXTERNAL_ANSWER_MODEL is not a valid model name");
    }
  }

  /** Returns null when no external endpoint is configured; a partial configuration is an error. */
  static ExternalAnswerModel from(Environment environment) {
    String baseUrl = blankToNull(environment.getProperty("rag.external-answer.base-url"));
    String apiKey = blankToNull(environment.getProperty("rag.external-answer.api-key"));
    String model = blankToNull(environment.getProperty("rag.external-answer.model"));
    if (baseUrl == null && apiKey == null && model == null) {
      return null;
    }
    if (baseUrl == null || apiKey == null || model == null) {
      throw new IllegalStateException("Set RAG_EXTERNAL_ANSWER_BASE_URL, RAG_EXTERNAL_ANSWER_API_KEY and "
          + "RAG_EXTERNAL_ANSWER_MODEL together, or none of them");
    }
    return new ExternalAnswerModel(baseUrl, apiKey, model);
  }

  String id() {
    return ID_PREFIX + model;
  }

  @Override
  public String toString() {
    return "ExternalAnswerModel[baseUrl=" + baseUrl + ", model=" + model + "]";
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }
}
