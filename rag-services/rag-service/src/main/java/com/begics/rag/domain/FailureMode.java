package com.begics.rag.domain;

/**
 * Root-cause categories for unhelpful answers, derived from user feedback.
 * The classifier maps an unhelpful answer to exactly one of these modes.
 */
public enum FailureMode {
  /** The answer was correct but the user still found it unhelpful (e.g. too terse). */
  UNCLASSIFIED,
  /** The retrieved evidence did not contain the information needed to answer. */
  KNOWLEDGE_GAP,
  /** The answer contradicted or ignored the retrieved evidence. */
  HALLUCINATION,
  /** The answer was correct but poorly phrased, too verbose, or off-topic. */
  PRESENTATION,
  /** The question was ambiguous or out of scope for the indexed sources. */
  OUT_OF_SCOPE
}
