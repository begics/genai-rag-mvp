package com.begics.rag.preparation;

import com.begics.rag.domain.TextStatistics;
import java.text.BreakIterator;
import java.util.Locale;

final class ExtractedTextStatistics {
  private ExtractedTextStatistics() {}

  static TextStatistics calculate(String text) {
    long characters = text.codePointCount(0, text.length());
    long letters = text.codePoints().filter(Character::isLetter).count();
    BreakIterator boundaries = BreakIterator.getWordInstance(Locale.ROOT);
    boundaries.setText(text);
    long words = 0;
    for (int start = boundaries.first(), end = boundaries.next();
         end != BreakIterator.DONE; start = end, end = boundaries.next()) {
      if (text.substring(start, end).codePoints().anyMatch(Character::isLetterOrDigit)) {
        words++;
      }
    }
    return new TextStatistics(characters, letters, words);
  }
}
