package com.begics.rag.quality;

import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

final class QualityAssessmentParser {
  private static final Set<String> CONCERNS = Set.of(
      "NONE", "LOW_RELEVANCE", "UNSUPPORTED_CLAIMS", "CITATION_MISMATCH", "INSUFFICIENT_EVIDENCE", "OTHER");

  private QualityAssessmentParser() {}

  static QualityAssessment parse(JsonNode response, ObjectMapper mapper) {
    String content = response.path("choices").path(0).path("message").path("content").asText();
    if (content.isBlank()) {
      throw new IllegalArgumentException("Quality judge returned no assessment");
    }
    JsonNode scores = mapper.readTree(content);
    String concern = scores.path("concern").asText();
    if (!CONCERNS.contains(concern)) {
      throw new IllegalArgumentException("Quality judge returned an invalid concern category");
    }
    return new QualityAssessment(
        score(scores.path("relevance")),
        score(scores.path("groundedness")),
        score(scores.path("citation_support")),
        concern,
        tokenCount(response.path("usage").path("prompt_tokens")),
        tokenCount(response.path("usage").path("completion_tokens")));
  }

  private static int score(JsonNode value) {
    int score;
    try {
      score = Integer.parseInt(value.toString());
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("Quality judge returned a non-integer score", exception);
    }
    if (score < 0 || score > 4) {
      throw new IllegalArgumentException("Quality judge scores must be between 0 and 4");
    }
    return score;
  }

  private static Integer tokenCount(JsonNode value) {
    if (value.isMissingNode() || value.isNull()) {
      return null;
    }
    try {
      int count = Integer.parseInt(value.toString());
      return count >= 0 ? count : null;
    } catch (NumberFormatException exception) {
      return null;
    }
  }
}