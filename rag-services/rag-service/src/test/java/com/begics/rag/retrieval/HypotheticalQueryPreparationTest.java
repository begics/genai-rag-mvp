package com.begics.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class HypotheticalQueryPreparationTest {
  @Test
  void returnsCleanModelGeneratedTextForEmbeddingAndFallsBackToTheRealQueryWhenBlank() {
    List<String> prompts = new ArrayList<>();
    Iterator<String> modelResponses = List.of("A useful passage\u200B.", "  ").iterator();
    var preparation = new HypotheticalQueryPreparation((instruction, prompt) -> {
      assertThat(instruction).contains("hypothetical passage");
      prompts.add(prompt);
      return modelResponses.next();
    });

    assertThat(preparation.embeddingText("Original question", "keyword query"))
        .isEqualTo("A useful passage.");
    assertThat(preparation.embeddingText("Original question", "keyword query")).isEqualTo("keyword query");

    assertThat(prompts).containsExactly(
        "Original question:\nOriginal question\nSearch query:\nkeyword query",
        "Original question:\nOriginal question\nSearch query:\nkeyword query");
  }
}