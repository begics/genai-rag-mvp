package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class TextChunkerTest {
  private final TextChunker chunker = new TextChunker();
  private final JTokkitTokenCountEstimator tokenCounter = new JTokkitTokenCountEstimator();

  @Test
  void combinesParagraphsAndKeepsChunksWithinTheTokenLimitWithOverlap() {
    String first = "alpha ".repeat(500).strip();
    String second = "beta ".repeat(500).strip();

    List<IndexingChunk> chunks = chunker.split(first + "\n\n" + second);

    assertThat(chunks).hasSize(2);
    assertThat(chunks).allMatch(chunk -> tokenCounter.estimate(chunk.content()) <= 800);
    assertThat(chunks.get(0).sequence()).isZero();
    assertThat(chunks.get(0).content()).contains("alpha");
    assertThat(chunks.get(1).content()).contains("beta");
    assertThat(chunks.get(1).content()).contains("alpha");
  }

  @Test
  void splitsVeryLongParagraphsWithinTheTokenLimitAndOverlapsAdjacentChunks() {
    String text = "word ".repeat(2_000).strip();

    List<IndexingChunk> chunks = chunker.split(text);

    assertThat(chunks).hasSizeGreaterThan(2);
    assertThat(chunks).allMatch(chunk -> tokenCounter.estimate(chunk.content()) <= 800);
    for (int i = 1; i < chunks.size(); i++) {
      assertThat(chunks.get(i).sequence()).isEqualTo(i);
      String previous = chunks.get(i - 1).content();
      String overlap = previous.substring(previous.length() - 100);
      assertThat(chunks.get(i).content()).contains(overlap);
    }
  }

  @Test
  void usesConfiguredChunkSizeAndOverlap() {
    String text = "word ".repeat(2_000).strip();
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
          "chunking-test", Map.of("app.chunking.chunk-size", "256", "app.chunking.chunk-overlap", "40")));
      context.register(TextChunkerConfiguration.class);
      context.refresh();
      TextChunker configuredChunker = context.getBean(TextChunker.class);

      List<IndexingChunk> chunks = configuredChunker.split(text);

      assertThat(chunks).hasSizeGreaterThan(2);
      assertThat(chunks).allMatch(chunk -> tokenCounter.estimate(chunk.content()) <= 256);
      for (int i = 1; i < chunks.size(); i++) {
        String previous = chunks.get(i - 1).content();
        assertThat(chunks.get(i).content()).contains(previous.substring(previous.length() - 40));
      }
    }
  }

  @Test
  void rejectsInvalidChunkSettings() {
    assertThatIllegalArgumentException().isThrownBy(() -> new TextChunker(0, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> new TextChunker(100, -1));
    assertThatIllegalArgumentException().isThrownBy(() -> new TextChunker(100, 100));
  }

  @Test
  void ignoresBlankParagraphsAndReturnsNoChunksForWhitespace() {
    assertThat(chunker.split(" \n\n\t ")).isEmpty();
    assertThat(chunker.split("first\n\n\nsecond"))
        .containsExactly(new IndexingChunk(0, "first\n\nsecond"));
  }

  @Test
  void preservesMarkdownTablesListsAndCodeFencesWithoutInjectingBlankLines() {
    String markdown = """
        # Pricing Table

        | Plan | Price |
        | --- | --- |
        | Starter | 10 |
        | Pro | 49 |

        - First item
          - Nested item
        - Second item

        ```yaml
        timeout: 30
        retries: 3
        ```
        """;

    List<IndexingChunk> chunks = chunker.split(markdown);

    assertThat(chunks).hasSize(1);
    String content = chunks.get(0).content();
    assertThat(content).contains("| Plan | Price |\n| --- | --- |\n| Starter | 10 |\n| Pro | 49 |");
    assertThat(content).contains("- First item\n  - Nested item\n- Second item");
    assertThat(content).contains("```yaml\ntimeout: 30\nretries: 3\n```");
  }
}
