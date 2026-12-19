package com.begics.rag.retrieval;

import java.util.Locale;

/**
 * How much effort one question gets. {@code passages} replaces the workspace's passage limit (null = the workspace's),
 * {@code neighbours} the neighbour radius (null = the setting), and {@code secondSearch} allows the corrective second
 * search. Deep also uses Agent mode, which the browser chooses.
 */
public enum AnswerPreset {
  FAST(3, 0, false),
  BALANCED(null, null, true),
  DEEP(8, 2, true);

  private final Integer passages;
  private final Integer neighbours;
  private final boolean secondSearch;

  AnswerPreset(Integer passages, Integer neighbours, boolean secondSearch) {
    this.passages = passages;
    this.neighbours = neighbours;
    this.secondSearch = secondSearch;
  }

  public Integer passages() {
    return passages;
  }

  public Integer neighbours() {
    return neighbours;
  }

  public boolean secondSearch() {
    return secondSearch;
  }

  /** {@code null} or blank is Balanced; anything else must name a preset. */
  public static AnswerPreset parse(String value) {
    if (value == null || value.isBlank()) return BALANCED;
    try {
      return valueOf(value.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException unknown) {
      throw new IllegalArgumentException("Unknown preset: use fast, balanced or deep");
    }
  }
}
