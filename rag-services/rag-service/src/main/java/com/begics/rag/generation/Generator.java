package com.begics.rag.generation;

import java.util.function.Consumer;

/** Generation stage: turns retrieved context plus the question into a grounded answer. */
public interface Generator {
  default void validateModel(String model) {
    if (model != null && !model.isBlank()) {
      throw new IllegalArgumentException("Answer model is not enabled");
    }
  }

  default GenerationResult generate(GenerationRequest request) {
    return generate(request, text -> {});
  }

  /**
   * Generates like {@link #generate(GenerationRequest)} and reports the draft text to {@code onDraft}
   * before grounding is verified. The draft is not the answer: the result may replace it.
   */
  GenerationResult generate(GenerationRequest request, Consumer<String> onDraft);
}
