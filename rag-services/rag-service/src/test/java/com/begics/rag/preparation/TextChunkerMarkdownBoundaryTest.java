package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Pins which lines the chunker treats as section headings and code fences. Every document here fits in one token
 * chunk, so the number of chunks is the number of recognised sections: a mistaken heading or fence changes it.
 * Added after mutation testing showed these boundary rules were barely exercised.
 */
class TextChunkerMarkdownBoundaryTest {
  private final TextChunker chunker = new TextChunker();

  private int sections(String text) {
    return chunker.split(text).size();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', textBlock = """
      two top-level headings                   | '# A\\na\\n# B\\nb'                | 2
      three spaces of indentation is allowed   | '# A\\na\\n   # B\\nb'             | 2
      four spaces is an indented code block    | '# A\\na\\n    # B\\nb'            | 1
      no space after the marker                | '# A\\na\\n#B\\nb'                 | 1
      a bare marker line is a heading          | '# A\\na\\n#\\nb'                  | 2
      a tab after the marker is allowed        | '# A\\na\\n#\\tB\\nb'              | 2
      six markers are a heading                | '###### A\\na\\n###### B\\nb'      | 2
      seven markers are not a heading          | '####### A\\na\\n####### B\\nb'    | 1
      a heading of a deeper level stays inside | '# A\\na\\n## B\\nb'               | 1
      """)
  void recognisesHeadingsByCommonMarkRules(String name, String encoded, int expected) {
    assertThat(sections(decode(encoded))).as(name).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', textBlock = """
      backtick fence hides a heading            | '# A\\n```\\n# X\\n```\\n# B\\nb'                         | 2
      tilde fence hides a heading               | '# A\\n~~~\\n# X\\n~~~\\n# B\\nb'                         | 2
      a longer closing fence closes             | '# A\\n```\\ncode\\n````\\n# B\\nb'                       | 2
      a shorter closing fence does not close    | '# A\\n````\\n# X\\n```\\n# Y\\n````\\n# B\\nb'           | 2
      closing fence with trailing text is code  | '# A\\n```\\n# X\\n``` text\\n# Y\\n```\\n# B\\nb'         | 2
      other marker does not close               | '# A\\n```\\n# X\\n~~~\\n# Y\\n```\\n# B\\nb'             | 2
      three-space fence opens                   | '# A\\n   ```\\n# X\\n   ```\\n# B\\nb'                 | 2
      four-space closing line does not close    | '# A\\n```\\n# X\\n    ```\\n# Y\\n```\\n# B\\nb'       | 2
      four-space opening line is not a fence    | '# A\\n    ```\\n# B\\nb'                            | 2
      two backticks are not a fence             | '# A\\n``\\n# B\\nb'                                  | 2
      an unclosed fence hides the rest          | '# A\\n```\\n# B\\nb'                                  | 1
      """)
  void recognisesFencesByCommonMarkRules(String name, String encoded, int expected) {
    assertThat(sections(decode(encoded))).as(name).isEqualTo(expected);
  }

  @Test
  void keepsTextInsideAHiddenFenceWithItsSection() {
    List<IndexingChunk> chunks = chunker.split("# A\n```\n# X\n```\n# B\nb");

    assertThat(chunks).extracting(IndexingChunk::content)
        .containsExactly("# A\n```\n# X\n```", "# B\nb");
    assertThat(chunks).extracting(IndexingChunk::sequence).containsExactly(0, 1);
  }

  @Test
  void normalisesLineEndingsTrailingSpacesAndRunsOfBlankLines() {
    List<IndexingChunk> chunks = chunker.split("first line   \r\n\r\n\r\n\r\nsecond line\r\nthird line\t\r\n");

    assertThat(chunks).extracting(IndexingChunk::content)
        .containsExactly("first line\n\nsecond line\nthird line");
  }

  @Test
  void neverLosesWordsWhenALongDocumentIsSplit() {
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < 1_500; i++) text.append("term").append(i).append(i % 40 == 39 ? "\n\n" : " ");

    List<IndexingChunk> chunks = chunker.split(text.toString());
    String joined = String.join("\n", chunks.stream().map(IndexingChunk::content).toList());

    assertThat(chunks).hasSizeGreaterThan(1);
    for (int i = 0; i < 1_500; i++) assertThat(joined).contains("term" + i);
    assertThat(chunks).extracting(IndexingChunk::sequence)
        .containsExactlyElementsOf(java.util.stream.IntStream.range(0, chunks.size()).boxed().toList());
  }

  private static String decode(String encoded) {
    String inner = encoded.startsWith("'") && encoded.endsWith("'")
        ? encoded.substring(1, encoded.length() - 1) : encoded;
    return inner.replace("\\n", "\n").replace("\\t", "\t");
  }
}
