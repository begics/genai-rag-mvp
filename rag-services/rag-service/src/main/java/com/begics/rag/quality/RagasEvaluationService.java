package com.begics.rag.quality;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Service
public class RagasEvaluationService {
  private static final Set<String> REQUIRED_FIELDS =
      Set.of("user_input", "response", "retrieved_contexts", "reference");
  private static final int MAX_RECORDS = 1_000;

  private final RagasEvaluationClient client;

  public RagasEvaluationService(RagasEvaluationClient client) {
    this.client = client;
  }

  public JsonNode start(UUID workspaceId, StartRequest request) {
    if (request == null || request.dataset() == null || request.dataset().isBlank()
        || request.dataset().strip().length() > 120
        || request.records() == null || request.records().isEmpty()
        || request.records().size() > MAX_RECORDS) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
          "A dataset name and between 1 and 1000 records are required");
    }
    List<JsonNode> records = request.records();
    for (JsonNode record : records) {
      validateRecord(record);
    }
    return client.start(workspaceId, request.dataset().strip(), records);
  }

  public JsonNode list(UUID workspaceId) {
    return client.list(workspaceId);
  }

  public JsonNode get(UUID workspaceId, UUID jobId) {
    return client.get(workspaceId, jobId);
  }

  private static void validateRecord(JsonNode record) {
    if (record == null || !record.isObject() || record.size() != REQUIRED_FIELDS.size()
        || REQUIRED_FIELDS.stream().anyMatch(field -> !record.has(field))) {
      throw invalidRecord();
    }
    for (String field : List.of("user_input", "response", "reference")) {
      JsonNode value = record.get(field);
      if (value == null || !value.isTextual() || value.stringValue().isBlank()) {
        throw invalidRecord();
      }
    }
    JsonNode contexts = record.get("retrieved_contexts");
    if (contexts == null || !contexts.isArray() || contexts.isEmpty()) {
      throw invalidRecord();
    }
    for (JsonNode value : contexts) {
      if (!value.isTextual() || value.stringValue().isBlank()) {
        throw invalidRecord();
      }
    }
  }

  private static ResponseStatusException invalidRecord() {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST,
        "Each RAGAS record requires user_input, response, retrieved_contexts, and reference");
  }

  public record StartRequest(String dataset, List<JsonNode> records) {}
}
