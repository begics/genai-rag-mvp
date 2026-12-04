package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;

/** Receives progress of a running query so it can be shown before the verified answer is ready. */
public interface AnswerProgress {
  AnswerProgress NONE = new AnswerProgress() {};

  /** A completed agent step. */
  default void step(ApiModels.AgentStepResponse step) {}

  /** Draft answer text, produced before grounding is verified; the final answer may replace it. */
  default void draft(String text) {}
}
