package com.begics.rag.model;

import java.util.List;

public interface AgentPlanner {
  AgentPlan plan(String question, List<AgentDocument> documents);

  static boolean isUsableSearchQuery(String query) {
    if (query == null || query.isBlank() || query.length() > 500) return false;
    String normalized = query.strip().toLowerCase(java.util.Locale.ROOT);
    return !java.util.Set.of("null", "none", "n/a").contains(normalized)
        && query.codePoints().anyMatch(Character::isLetterOrDigit);
  }

  default String modelId() { return ""; }

  default List<String> availableModels() { return List.of(); }

  default AgentPlanner select(String model) {
    if (model == null || model.isBlank()) return this;
    throw new IllegalArgumentException("Planner model is not enabled");
  }

  final class InvalidPlanException extends IllegalStateException {
    public InvalidPlanException(String message) {
      super(message);
    }

    public InvalidPlanException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  final class PlannerUnavailableException extends IllegalStateException {
    public PlannerUnavailableException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  record AgentPlan(
      List<String> searchQueries,
      String firstDocumentId,
      String secondDocumentId,
      String comparisonRationale) {}

  record AgentDocument(String id, String filename, String type) {}
}
