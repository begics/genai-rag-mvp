package com.begics.rag.generation;

import java.util.function.Consumer;

public interface ChatModel {
  String answer(String question, String context);

  default String modelId() { return ""; }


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
