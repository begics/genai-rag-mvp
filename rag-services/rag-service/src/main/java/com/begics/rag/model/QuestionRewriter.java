package com.begics.rag.model;

import java.util.List;

/** Turns a follow-up question into one that can be searched on its own, using the earlier turns of the chat. */
public interface QuestionRewriter {
  /** One earlier turn: the question and the start of its answer. */
  record Turn(String question, String answer) {}

  String standalone(String question, List<Turn> history);

  default String modelId() {
    return "";
  }
}
