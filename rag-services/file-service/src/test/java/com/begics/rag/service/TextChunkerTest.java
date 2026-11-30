package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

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
  void ignoresBlankParagraphsAndReturnsNoChunksForWhitespace() {
    assertThat(chunker.split(" \n\n\t ")).isEmpty();
    assertThat(chunker.split("first\n\n\nsecond"))
        .containsExactly(new IndexingChunk(0, "first\n\nsecond"));
  }
}
