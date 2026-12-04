package com.begics.rag.domain;

import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Counts reported by the document converter, not counts inferred from text chunks. */
public record DocumentLayout(Integer physicalPages, Integer detectedPictures, Integer detectedTables,
                             List<PageSpan> pageSpans, String pageTextHash, Integer slideCount) {
  public DocumentLayout(Integer physicalPages, Integer detectedPictures, Integer detectedTables) {
    this(physicalPages, detectedPictures, detectedTables, List.of(), null, null);
  }

  public DocumentLayout(Integer physicalPages, Integer detectedPictures, Integer detectedTables,
      List<PageSpan> pageSpans, String pageTextHash) {
    this(physicalPages, detectedPictures, detectedTables, pageSpans, pageTextHash, null);
  }

  public DocumentLayout {
    if (physicalPages != null && physicalPages < 1
        || detectedPictures != null && detectedPictures < 0
        || detectedTables != null && detectedTables < 0
        || slideCount != null && slideCount < 1) {
      throw new IllegalArgumentException("Invalid document layout counts");
    }
    pageSpans = pageSpans == null ? List.of() : List.copyOf(pageSpans);
    if (pageSpans.size() > 50_000 || !pageSpans.isEmpty() && pageTextHash == null
        || pageTextHash != null && (physicalPages == null || !pageTextHash.matches("[0-9a-f]{64}"))) {
      throw new IllegalArgumentException("Invalid document page spans");
    }
    int previousEnd = 0;
    for (PageSpan span : pageSpans) {
      if (span == null || span.start() < previousEnd || span.end() <= span.start()
          || span.pageNumber() < 1 || span.pageNumber() > physicalPages) {
        throw new IllegalArgumentException("Invalid document page spans");
      }
      previousEnd = span.end();
    }
  }

  /** UTF-16 offsets into the exact extracted Markdown; the end is exclusive. */
  public record PageSpan(int start, int end, int pageNumber) {}

  public static String textHash(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }
}
