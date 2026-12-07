package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.UUID;

/** A single retrieval-and-answer operation, optionally using planner-produced search queries. */
public record QueryCommand(
    String question,
    List<String> searchQueries,
    UUID workspaceId,
    DocumentStore.DocumentFilter filter,
    String assistantMode,
    AnswerProgress progress,
    String promptVersion) {
  public QueryCommand {
    searchQueries = List.copyOf(searchQueries);
    progress = progress == null ? AnswerProgress.NONE : progress;
  }

  public static QueryCommand direct(
      ApiModels.QueryRequest request, UUID workspaceId, AnswerProgress progress) {
    return new QueryCommand(request.question(), List.of(request.question()), workspaceId,
        new DocumentStore.DocumentFilter(request.source(), request.documentType()),
        request.assistantMode(), progress, request.promptVersion());
  }
}