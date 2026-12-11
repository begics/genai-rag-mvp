package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.domain.DocumentLayout;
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
  void assignsTheOnlyPhysicalPageButDoesNotGuessPagesForMultipageOrUnknownDocuments() {
    String text = "text ".repeat(1200);
    assertThat(chunker.split(text, new DocumentLayout(1, 0, 0, List.of(), DocumentLayout.textHash(text))))
        .allMatch(chunk -> Integer.valueOf(1).equals(chunk.pageNumber()));
    assertThat(chunker.split(text, new DocumentLayout(1, 0, 0)))
        .allMatch(chunk -> chunk.pageNumber() == null);
    assertThat(chunker.split(text + " changed", new DocumentLayout(1, 0, 0, List.of(),
        DocumentLayout.textHash(text))))
        .allMatch(chunk -> chunk.pageNumber() == null);
    assertThat(chunker.split(text, new DocumentLayout(3, 0, 0)))
        .allMatch(chunk -> chunk.pageNumber() == null);
    assertThat(chunker.split(text, null)).allMatch(chunk -> chunk.pageNumber() == null);
  }

  @Test
  void splitsMappedPdfParagraphsByPageAndKeepsAmbiguousLinesUnknown() {
    String text = "## Alpha\n\n## Omega";
    DocumentLayout layout = new DocumentLayout(3, 0, 0, List.of(
        new DocumentLayout.PageSpan(3, 8, 1), new DocumentLayout.PageSpan(13, 18, 3)), DocumentLayout.textHash(text));
    assertThat(chunker.split(text, layout)).containsExactly(
        new IndexingChunk(0, "## Alpha", 1, null, null),
        new IndexingChunk(1, "## Omega", 3, null, null));

    String combined = "Alpha Omega";
    DocumentLayout ambiguous = new DocumentLayout(3, 0, 0, List.of(
        new DocumentLayout.PageSpan(0, 5, 1), new DocumentLayout.PageSpan(6, 11, 3)),
        DocumentLayout.textHash(combined));
    assertThat(chunker.split(combined, ambiguous))
        .containsExactly(new IndexingChunk(0, combined));
    assertThat(chunker.split("Alpha extra", new DocumentLayout(3, 0, 0,
        List.of(new DocumentLayout.PageSpan(0, 5, 1)), DocumentLayout.textHash("Alpha extra"))))
        .containsExactly(new IndexingChunk(0, "Alpha extra"));
    assertThat(chunker.split("## Alter\n\n## Omega", layout))
        .allMatch(chunk -> chunk.pageNumber() == null);
  }

  @Test
  void ignoresOnlyValidUnmappedMarkdownHeadingMarkers() {
    String headings = "## Alpha\n\n  # Omega";
    DocumentLayout headingsLayout = new DocumentLayout(3, 0, 0, List.of(
        new DocumentLayout.PageSpan(3, 8, 1), new DocumentLayout.PageSpan(14, 19, 3)),
        DocumentLayout.textHash(headings));
    assertThat(chunker.split(headings, headingsLayout)).containsExactly(
        new IndexingChunk(0, "## Alpha", 1, null, null),
        new IndexingChunk(1, "# Omega", 3, null, null));

    String conflicting = "## Alpha\n\nOmega";
    DocumentLayout conflictingLayout = new DocumentLayout(3, 0, 0, List.of(
        new DocumentLayout.PageSpan(0, 2, 1), new DocumentLayout.PageSpan(3, 8, 3),
        new DocumentLayout.PageSpan(10, 15, 3)), DocumentLayout.textHash(conflicting));
    assertThat(chunker.split(conflicting, conflictingLayout))
        .containsExactly(new IndexingChunk(0, conflicting));

    for (String prefix : List.of("#", "####### ", "    # ", "#".repeat(20_000))) {
      String text = prefix + "Alpha\n\nOmega";
      int alpha = prefix.length();
      int omega = text.indexOf("Omega");
      DocumentLayout layout = new DocumentLayout(3, 0, 0, List.of(
          new DocumentLayout.PageSpan(alpha, alpha + 5, 1),
          new DocumentLayout.PageSpan(omega, omega + 5, 3)), DocumentLayout.textHash(text));
      assertThat(chunker.split(text, layout).getFirst().pageNumber())
          .as("unmapped literal prefix %s", prefix.length()).isNull();
    }
  }

  @Test
  void preservesWithinPageOverlapWithoutInventingCrossPageLocations() {
    String first = "alpha ".repeat(1_200).strip();
    String second = "beta ".repeat(1_200).strip();
    String text = first + "\n\n" + second;
    DocumentLayout layout = new DocumentLayout(2, 0, 0, List.of(
        new DocumentLayout.PageSpan(0, first.length(), 1),
        new DocumentLayout.PageSpan(first.length() + 2, text.length(), 2)), DocumentLayout.textHash(text));

    List<IndexingChunk> chunks = chunker.split(text, layout);

    assertThat(chunks.stream().filter(chunk -> Integer.valueOf(1).equals(chunk.pageNumber())).toList())
        .hasSizeGreaterThan(1).allMatch(chunk -> !chunk.content().contains("beta"));
    assertThat(chunks.stream().filter(chunk -> Integer.valueOf(2).equals(chunk.pageNumber())).toList())
        .hasSizeGreaterThan(1).allMatch(chunk -> !chunk.content().contains("alpha"));
    assertThat(chunks).allMatch(chunk -> tokenCounter.estimate(chunk.content()) <= 800);
    for (int i = 1; i < chunks.size(); i++) {
      IndexingChunk previous = chunks.get(i - 1);
      IndexingChunk current = chunks.get(i);
      assertThat(current.sequence()).isEqualTo(i);
      if (previous.pageNumber().equals(current.pageNumber())) {
        assertThat(current.content()).contains(previous.content().substring(previous.content().length() - 100));
      }
    }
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

  @Test
  void delimitsChunksAtTheHighestHeadingLevelPresent() {
    String firstSection = "# First\n\n" + "alpha ".repeat(500)
        + "\n\n## Detail\n\n" + "detail ".repeat(100);
    String secondSection = "# Second\n\n" + "beta ".repeat(500);

    List<IndexingChunk> chunks = chunker.split(firstSection + "\n\n" + secondSection);

    assertThat(chunks).hasSizeGreaterThanOrEqualTo(2);
    assertThat(chunks).allSatisfy(chunk ->
        assertThat(chunk.content()).startsWith("#"));
    assertThat(chunks).filteredOn(chunk -> chunk.content().contains("alpha"))
        .allMatch(chunk -> chunk.content().contains("## Detail") || !chunk.content().contains("detail"));
    assertThat(chunks).noneMatch(chunk ->
        chunk.content().contains("alpha") && chunk.content().contains("beta"));
  }

  @Test
  void separatesPeerHeadingsEvenWhenTheDocumentFitsInOneTokenChunk() {
    String markdown = """
        # First

        First section.

        # Second

        Second section.
        """;

    assertThat(chunker.split(markdown))
        .extracting(IndexingChunk::content)
        .containsExactly("# First\n\nFirst section.", "# Second\n\nSecond section.");
  }

  @Test
  void usesDeeperHeadingsOnlyWhenAParentSectionExceedsTheTokenLimit() {
    String firstChild = "## Child one\n\n" + "alpha ".repeat(900);
    String secondChild = "## Child two\n\n" + "beta ".repeat(900);
    String document = "# Parent\n\nParent introduction.\n\n" + firstChild + "\n\n" + secondChild;

    List<IndexingChunk> chunks = chunker.split(document);

    assertThat(chunks).noneMatch(chunk ->
        chunk.content().contains("alpha") && chunk.content().contains("beta"));
    assertThat(chunks).anyMatch(chunk -> chunk.content().startsWith("## Child one"));
    assertThat(chunks).anyMatch(chunk -> chunk.content().startsWith("## Child two"));
    assertThat(chunks).allMatch(chunk -> tokenCounter.estimate(chunk.content()) <= 800);
  }

  @Test
  void doesNotTreatHeadingsInsideFencedCodeAsSectionBoundaries() {
    String document = """
        # Actual heading

        ```markdown
        # Example heading
        ```

        %s
        ## Second section

        %s
        """.formatted("alpha ".repeat(800), "beta ".repeat(800));

    List<IndexingChunk> chunks = chunker.split(document);

    assertThat(chunks).noneMatch(chunk -> chunk.content().equals("# Example heading"));
    assertThat(chunks).anyMatch(chunk -> chunk.content().startsWith("## Second section"));
  }
}
