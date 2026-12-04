package com.begics.rag.model;

import java.util.List;
import java.util.function.Function;

final class SelectableAgentPlanner implements AgentPlanner {
  private final ModelChoices<AgentPlanner> choices;

  SelectableAgentPlanner(String defaultModel, String additionalModels, Function<String, AgentPlanner> factory) {
    choices = new ModelChoices<>(defaultModel, additionalModels, factory);
  }

  @Override
  public String modelId() { return choices.defaultModel(); }

  @Override
  public List<String> availableModels() { return choices.ids(); }

  @Override
  public AgentPlanner select(String id) { return choices.select(id); }

  @Override
  public AgentPlan plan(String question, List<AgentDocument> documents) {
    return select(null).plan(question, documents);
  }
}
