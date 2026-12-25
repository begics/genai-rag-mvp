package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.store.QueryDiagnosticsStore;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class QueryDiagnosticsService {
  private final QueryDiagnosticsStore store;
  private final ObjectMapper mapper;

  public QueryDiagnosticsService(QueryDiagnosticsStore store, ObjectMapper mapper) {
    this.store = store;
    this.mapper = mapper;
  }

  public JsonNode find(UUID workspace, UUID id) {
    return mapper.readTree(store.find(workspace, id).orElseThrow(() ->
        new ResponseStatusException(HttpStatus.NOT_FOUND, "Query diagnostics not found or expired")));
  }

  /** A recorded question (resolved, when it was a follow-up) and its answer. */
  public record Answered(String question, ApiModels.QueryResponse response) {}

  public Answered answered(UUID workspace, UUID id) {
    JsonNode record = find(workspace, id);
    if (!record.path("response").isObject()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This question has no recorded answer");
    }
    return new Answered(record.path("question").asString(""),
        mapper.treeToValue(record.path("response"), ApiModels.QueryResponse.class));
  }

  @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3600000)
  public void deleteExpired() {
    store.deleteExpired();
  }
}
