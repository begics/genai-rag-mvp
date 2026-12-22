package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.UUID;

/**
 * A single retrieval-and-answer operation, optionally using planner-produced search queries. {@code history} holds
 * earlier chat turns for resolving a follow-up question; {@code noCache} answers anew instead of reusing an answer.
 */
public record QueryCommand(
    String question,
    List<String> searchQueries,
    UUID workspaceId,
    DocumentStore.DocumentFilter filter,
    String assistantMode,
    AnswerProgress progress,
    String promptVersion,
    boolean mayImportPapers,
    List<ApiModels.ConversationTurn> history,
    boolean noCache,
    com.begics.rag.retrieval.AnswerPreset preset,
    boolean presetExplicit) {
  public QueryCommand(
      String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter,
      String assistantMode, AnswerProgress progress, String promptVersion, boolean mayImportPapers,
      List<ApiModels.ConversationTurn> history, boolean noCache, com.begics.rag.retrieval.AnswerPreset preset) {
    this(question, searchQueries, workspaceId, filter, assistantMode, progress, promptVersion, mayImportPapers,
        history, noCache, preset, true);
  }

  public QueryCommand(
      String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter,
      String assistantMode, AnswerProgress progress, String promptVersion, boolean mayImportPapers,
      List<ApiModels.ConversationTurn> history, boolean noCache) {
    this(question, searchQueries, workspaceId, filter, assistantMode, progress, promptVersion, mayImportPapers,
        history, noCache, com.begics.rag.retrieval.AnswerPreset.BALANCED);
  }

  public QueryCommand(
      String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter,
      String assistantMode, AnswerProgress progress, String promptVersion) {
    this(question, searchQueries, workspaceId, filter, assistantMode, progress, promptVersion, false);
  }

  public QueryCommand(
      String question, List<String> searchQueries, UUID workspaceId, DocumentStore.DocumentFilter filter,
      String assistantMode, AnswerProgress progress, String promptVersion, boolean mayImportPapers) {
    this(question, searchQueries, workspaceId, filter, assistantMode, progress, promptVersion, mayImportPapers,
        List.of(), false);
  }

  public QueryCommand {
    searchQueries = List.copyOf(searchQueries);
    progress = progress == null ? AnswerProgress.NONE : progress;
    history = history == null ? List.of() : List.copyOf(history);
    preset = preset == null ? com.begics.rag.retrieval.AnswerPreset.BALANCED : preset;
  }

  public static QueryCommand direct(
      ApiModels.QueryRequest request, UUID workspaceId, AnswerProgress progress) {
    return direct(request, workspaceId, progress, false);
  }

  /** {@code mayImportPapers}: the caller may import papers, so paper suggestions may be offered. */
  public static QueryCommand direct(
      ApiModels.QueryRequest request, UUID workspaceId, AnswerProgress progress, boolean mayImportPapers) {
    boolean explicit = !com.begics.rag.retrieval.DifficultyRouter.isAutoOrBlank(request.preset());
    com.begics.rag.retrieval.AnswerPreset preset = explicit
        ? preset(request.preset()) : com.begics.rag.retrieval.AnswerPreset.BALANCED;
    return new QueryCommand(request.question(), List.of(request.question()), workspaceId,
        new DocumentStore.DocumentFilter(request.source(), request.documentType(), request.sources()),
        request.assistantMode(), progress, request.promptVersion(), mayImportPapers,
        request.history(), Boolean.TRUE.equals(request.noCache()), preset, explicit);
  }

  /** The named preset, or a 400 answer for an unknown name. */
  public static com.begics.rag.retrieval.AnswerPreset preset(String name) {
    try {
      return com.begics.rag.retrieval.AnswerPreset.parse(name);
    } catch (IllegalArgumentException unknown) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, unknown.getMessage());
    }
  }

  /** Returns a copy with the selected preset marked explicit so it is not routed again. */
  public QueryCommand withPreset(com.begics.rag.retrieval.AnswerPreset selected) {
    return new QueryCommand(question, searchQueries, workspaceId, filter, assistantMode, progress, promptVersion,
        mayImportPapers, history, noCache, selected, true);
  }

  /** The same operation for a standalone question: searched and answered as that question, without history. */
  public QueryCommand standalone(String standaloneQuestion) {
    List<String> queries = searchQueries.equals(List.of(question)) ? List.of(standaloneQuestion) : searchQueries;
    return new QueryCommand(standaloneQuestion, queries, workspaceId, filter, assistantMode, progress, promptVersion,
        mayImportPapers, List.of(), noCache, preset, presetExplicit);
  }
}
