package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.TextStatistics;
import org.junit.jupiter.api.Test;

class ExtractedTextStatisticsTest {
  @Test
  void countsUnicodeCodePointsLettersAndWordSegments() {
    assertThat(ExtractedTextStatistics.calculate("Hello, café 42 😀"))
        .isEqualTo(new TextStatistics(16, 9, 3));
  }

  @Test
  void countsEmptyAndPunctuationOnlyText() {
    assertThat(ExtractedTextStatistics.calculate("")).isEqualTo(new TextStatistics(0, 0, 0));
    assertThat(ExtractedTextStatistics.calculate("!?")).isEqualTo(new TextStatistics(2, 0, 0));
  }
}
