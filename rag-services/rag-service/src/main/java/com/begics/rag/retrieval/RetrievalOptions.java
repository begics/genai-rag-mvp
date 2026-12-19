package com.begics.rag.retrieval;

/**
 * How the final passages are chosen after reranking. {@code neighbours}: passages before and after each hit added
 * to its answer context (0 = none). {@code maxPerDocument}: at most this many hits from one document unless fewer
 * documents exist (0 = no cap). {@code broadQuestions}: summary and comparison questions get twice the passages.
 */
public record RetrievalOptions(int neighbours, int maxPerDocument, boolean broadQuestions) {
  public static final RetrievalOptions NONE = new RetrievalOptions(0, 0, false);
  public static final int MAX_NEIGHBOURS = 2;
  /** Characters of neighbouring text kept on each side of a hit. */
  public static final int NEIGHBOUR_CHARS = 1_500;

  public RetrievalOptions {
    if (neighbours < 0 || neighbours > MAX_NEIGHBOURS) throw new IllegalArgumentException("neighbours must be 0 to " + MAX_NEIGHBOURS);
    if (maxPerDocument < 0) throw new IllegalArgumentException("maxPerDocument must not be negative");
  }
}
