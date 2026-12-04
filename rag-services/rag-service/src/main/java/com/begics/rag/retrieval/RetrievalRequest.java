package com.begics.rag.retrieval;

import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.UUID;

public record RetrievalRequest(
    String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter) {
  public RetrievalRequest {
    searchQueries = List.copyOf(searchQueries);
  }
}
