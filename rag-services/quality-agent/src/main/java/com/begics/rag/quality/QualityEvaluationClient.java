package com.begics.rag.quality;

import java.util.List;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
final class QualityEvaluationClient {
  private static final String TOKEN_HEADER = "X-Quality-Agent-Token";
  private final QualityAgentProperties properties;
  private final RestClient client;

  QualityEvaluationClient(QualityAgentProperties properties, RestClient.Builder builder) {
    this.properties = properties;
    this.client = builder.clone()
        .baseUrl(properties.ragApiBaseUrl())
        .build();
  }

  List<WorkItem> claimBatch() {
    List<WorkItem> items = client.post().uri("/internal/quality-evaluations/claim")
        .header(TOKEN_HEADER, properties.internalToken())
        .retrieve().body(new ParameterizedTypeReference<>() {});
    return items == null ? List.of() : items;
  }

  void complete(WorkItem item, QualityAssessment assessment) {
    var result = new EvaluationResult(assessment.relevance(), assessment.groundedness(),
        assessment.citationSupport(), assessment.concern(), assessment.inputTokens(),
        assessment.outputTokens(), properties.model());
    client.post().uri("/internal/quality-evaluations/{id}/complete", item.diagnosticId())
        .header(TOKEN_HEADER, properties.internalToken())
        .body(result).retrieve().toBodilessEntity();
  }

  void fail(WorkItem item) {
    client.post().uri("/internal/quality-evaluations/{id}/fail", item.diagnosticId())
        .header(TOKEN_HEADER, properties.internalToken())
        .retrieve().toBodilessEntity();
  }

  record WorkItem(UUID diagnosticId, String detail) {}

  private record EvaluationResult(int relevance, int groundedness, int citationSupport,
                                  String concern, Integer inputTokens, Integer outputTokens,
                                  String model) {}
}