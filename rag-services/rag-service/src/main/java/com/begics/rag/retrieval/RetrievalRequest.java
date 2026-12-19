package com.begics.rag.retrieval;

import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.UUID;

/**
 * One search of the workspace. {@code candidateResults}, when set, widens the candidate pool beyond the workspace's
 * setting (used by the corrective second search); it never narrows it.
 */
public record RetrievalRequest(
    String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter,
    Integer candidateResults, AnswerPreset preset) {
  public RetrievalRequest {
    searchQueries = List.copyOf(searchQueries);
    preset = preset == null ? AnswerPreset.BALANCED : preset;
  }

  public RetrievalRequest(
      String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter,
      Integer candidateResults) {
    this(question, searchQueries, workspaceId, filter, candidateResults, AnswerPreset.BALANCED);
  }

  public RetrievalRequest(
      String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter) {
    this(question, searchQueries, workspaceId, filter, null);
  }
}
