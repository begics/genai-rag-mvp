package com.begics.rag.operating;

import java.util.Locale;

/** The operator's kill switch, from full service to none. */
public enum OperatingMode {
  /** Everything is served. */
  NORMAL,
  /** Everything is served; every page shows the operator's message. */
  WARN,
  /** No uploads, imports, catalog searches or indexing actions; questions are answered. */
  READ_ONLY,
  /** No model or outside calls: questions, uploads, imports and searches are refused and indexing pauses. */
  SUSPENDED;

  public static OperatingMode parse(String value) {
    try {
      return valueOf(String.valueOf(value).strip().toUpperCase(Locale.ROOT).replace('-', '_'));
    } catch (IllegalArgumentException unknown) {
      throw new IllegalArgumentException("Operating mode must be NORMAL, WARN, READ_ONLY or SUSPENDED");
    }
  }
}
