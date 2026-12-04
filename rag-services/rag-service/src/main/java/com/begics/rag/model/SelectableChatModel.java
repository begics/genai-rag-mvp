package com.begics.rag.model;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

final class SelectableChatModel implements StructuredChatModel {
  private final ModelChoices<StructuredChatModel> choices;

  SelectableChatModel(String defaultModel, String additionalModels, Function<String, StructuredChatModel> factory) {
    choices = new ModelChoices<>(defaultModel, additionalModels, factory);
  }

  @Override
  public String modelId() { return choices.defaultModel(); }

  @Override
  public List<String> availableModels() { return choices.ids(); }

  @Override
  public StructuredChatModel select(String id) { return choices.select(id); }

  @Override
  public String answer(String question, String context) { return select(null).answer(question, context); }

  @Override
  public String answer(String question, String context, Consumer<String> onText) {
    return select(null).answer(question, context, onText);
  }

  @Override
  public String answerWithSchema(String instructions, String context, String schema) {
    return select(null).answerWithSchema(instructions, context, schema);
  }
}
