package com.begics.rag.domain;

import java.util.Arrays;

/**
 * Removes characters that are invisible to a reader but readable by a model, which can hide instructions in a
 * document or a question ("ASCII smuggling" with Unicode tag characters, variation-selector encodings, zero-width
 * characters and text-direction overrides). Joiners that real scripts and emoji need (U+200C, U+200D), the emoji
 * presentation selectors (U+FE0E, U+FE0F) and left-to-right/right-to-left marks are kept.
 */
public final class InvisibleText {
  private InvisibleText() {}

  /** The cleaned text, how many characters were removed, and where (UTF-16 offsets in the original, ascending). */
  public record Cleaned(String text, int removed, int[] removedAt) {
    /** The offset in the cleaned text that an offset in the original text corresponds to. */
    public int map(int originalOffset) {
      int before = Arrays.binarySearch(removedAt, originalOffset);
      int count = before >= 0 ? before : -before - 1;
      return originalOffset - count;
    }
  }

  /** Whether a code point is removed. */
  public static boolean hidden(int codePoint) {
    return codePoint >= 0xE0000 && codePoint <= 0xE007F      // tag characters
        || codePoint >= 0xE0100 && codePoint <= 0xE01EF      // variation selectors 17-256
        || codePoint >= 0xFE00 && codePoint <= 0xFE0D        // variation selectors 1-14
        || codePoint == 0x200B                               // zero-width space
        || codePoint >= 0x2060 && codePoint <= 0x2064        // word joiner, invisible operators
        || codePoint == 0xFEFF                               // zero-width no-break space
        || codePoint == 0x180E                               // Mongolian vowel separator
        || codePoint == 0x00AD                               // soft hyphen
        || codePoint >= 0x202A && codePoint <= 0x202E        // direction embeddings and overrides
        || codePoint >= 0x2066 && codePoint <= 0x2069;       // direction isolates
  }

  public static Cleaned clean(String text) {
    if (text == null) return new Cleaned(null, 0, new int[0]);
    StringBuilder out = null;
    int[] removedAt = new int[0];
    int removed = 0;
    for (int i = 0; i < text.length(); ) {
      char unit = text.charAt(i);
      int codePoint = text.codePointAt(i);
      int width = Character.charCount(codePoint);
      boolean lone = Character.isSurrogate(unit) && width == 1;
      if (lone || hidden(codePoint)) {
        if (out == null) out = new StringBuilder(text.length()).append(text, 0, i);
        if (removedAt.length < removed + width) removedAt = Arrays.copyOf(removedAt, Math.max(8, removedAt.length * 2 + width));
        for (int k = 0; k < width; k++) removedAt[removed++] = i + k;
      } else if (out != null) {
        out.appendCodePoint(codePoint);
      }
      i += width;
    }
    if (out == null) return new Cleaned(text, 0, new int[0]);
    return new Cleaned(out.toString(), countCodePoints(text, removedAt, removed), Arrays.copyOf(removedAt, removed));
  }

  /** The text without hidden characters; null stays null. */
  public static String strip(String text) {
    return clean(text).text();
  }

  // "removed" counts characters as a reader would: one per code point, not per UTF-16 unit.
  private static int countCodePoints(String text, int[] units, int length) {
    int count = 0;
    for (int k = 0; k < length; k++) {
      if (!(k > 0 && units[k] == units[k - 1] + 1 && Character.isLowSurrogate(text.charAt(units[k]))
          && Character.isHighSurrogate(text.charAt(units[k - 1])))) {
        count++;
      }
    }
    return count;
  }
}
