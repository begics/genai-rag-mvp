package com.begics.rag.generation;

import java.util.function.Consumer;

public interface ChatModel {
  String answer(String question, String context);

  default String modelId() { return ""; }

  default java.util.List<String> availableModels() { return java.util.List.of(); }

  default ChatModel select(String model) {
    if (model == null || model.isBlank()) return this;
    throw new IllegalArgumentException("Answer model is not enabled");
  }

  /**
   * Answers while reporting the text as it is produced. The default reports the whole answer once;
   * providers that can stream override it. The pieces passed to {@code onText} concatenate to the result.
   */
  default String answer(String question, String context, Consumer<String> onText) {
    String answer = answer(question, context);
    onText.accept(answer);
    return answer;
  }
}
