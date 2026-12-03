package com.begics.rag.generation;

/** Generation stage: turns retrieved context plus the question into a grounded answer. */
public interface Generator {
  GenerationResult generate(GenerationRequest request);
}
