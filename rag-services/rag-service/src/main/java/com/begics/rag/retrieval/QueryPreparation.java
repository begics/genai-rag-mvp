package com.begics.rag.retrieval;

import java.util.List;

/**
 * Optional query rewriting/expansion hook that runs before embedding. The default keeps the
 * caller-supplied search queries (the question itself, or the agent-planned queries).
 */
@FunctionalInterface
public interface QueryPreparation {
  QueryPreparation IDENTITY = (question, searchQueries) -> searchQueries;

  List<String> prepare(String question, List<String> searchQueries);

  /** Dense-vector input for one search query; keyword search and reranking keep using {@code searchQuery}. */
  default String embeddingText(String question, String searchQuery) {
    return searchQuery;
  }
}
