package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.model.StructuredChatModel;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class StructuredChunkEnricherTest {
  private StructuredChatModel chat;
  private StructuredChunkEnricher enricher;

  @BeforeEach
  void setUp() {
    chat = mock(StructuredChatModel.class);
    enricher = new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 100, 1);
  }

  @Test
  void generatesThenVerifiesQuestionAnswerTextUsingAdjacentChunks() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("""
            {"questionsAndAnswers":[
              {"question":"What changes on page two?","answer":"The deployment requires approval."},
              {"question":"What is the page-one dependency?","answer":"The extractor writes Markdown."}
            ]}
            """)
        .thenReturn("""
            {"questionsAndAnswers":[
              {"question":"What changes on page two?","answer":"The deployment requires approval."}
            ]}
            """);

    List<IndexingChunk> chunks = List.of(
        new IndexingChunk(0, "Page one: the extractor writes Markdown.", 1, null, null),
        new IndexingChunk(1, "Page two: deployment requires approval.", 2, null, null));

    IndexingChunk enriched = enricher.enrich(chunks).getFirst();

    assertThat(enriched.content()).isEqualTo(chunks.getFirst().content());
    assertThat(enriched.pageNumber()).isEqualTo(1);
    assertThat(enriched.searchableContent())
        .contains("Q: What changes on page two?")
        .contains("A: The deployment requires approval.")
        .doesNotContain("page-one dependency");
    verify(chat, atLeastOnce()).answerWithSchema(
        anyString(), contains("\"pageNumber\":2"), anyString());
    verify(chat, times(4)).answerWithSchema(anyString(), anyString(), anyString());
  }

  @Test
  void permitsTheVerificationPassToRemoveAllCandidates() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("""
            {"questionsAndAnswers":[{"question":"Why?","answer":"Because it is stated."}]}
            """)
        .thenReturn("""
            {"questionsAndAnswers":[]}
            """);

    IndexingChunk original = new IndexingChunk(0, "A fact.");

    assertThat(enricher.enrich(List.of(original))).containsExactly(original);
  }

  @Test
  void boundsProviderCallsByTheConfiguredChunkLimit() {
    StructuredChunkEnricher bounded =
        new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 1, 0);
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("{\"questionsAndAnswers\":[]}");

    List<IndexingChunk> result = bounded.enrich(List.of(
        new IndexingChunk(0, "One"),
        new IndexingChunk(1, "Two")));

    assertThat(result).hasSize(2);
    verify(chat, times(1)).answerWithSchema(anyString(), anyString(), anyString());
  }

  @Test
  void rejectsMalformedGeneratedOutput() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("{\"questionsAndAnswers\":[{\"question\":\"Q\"}]}");

    assertThatThrownBy(() -> enricher.enrich(List.of(new IndexingChunk(0, "text"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("invalid structured output");
  }

  @Test
  void supportsAnAdditionalThirdInferencePass() {
    StructuredChunkEnricher threePass =
        new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 1, 0, 3);
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("""
            {"questionsAndAnswers":[
              {"question":"Initial?","answer":"Supported."}
            ]}
            """);

    assertThat(threePass.enrich(List.of(new IndexingChunk(0, "Evidence")))).singleElement()
        .satisfies(chunk -> assertThat(chunk.searchContent()).contains("Initial?", "Supported."));
    verify(chat, times(3)).answerWithSchema(anyString(), anyString(), anyString());
  }

  @Test
  void validatesEnrichmentLimits() {
    assertThatIllegalArgumentException().isThrownBy(
        () -> new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 0, 1));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 10_001, 1));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 1, -1));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 1, 4));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 1, 1, 1));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new StructuredChunkEnricher(chat, JsonMapper.builder().build(), 1, 1, 4));
  }

  @Test
  void acceptsNullEmptyAndUnstructuredProviderResults() {
    assertThat(enricher.enrich(null)).isEmpty();
    assertThat(enricher.enrich(List.of())).isEmpty();
    when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(" ");
    IndexingChunk original = new IndexingChunk(0, "Evidence");
    assertThat(enricher.enrich(List.of(original))).containsExactly(original);
  }

  @Test
  void rejectsMalformedPairShapesAndBounds() {
    for (String output : List.of(
        "not-json",
        "{}",
        "{\"other\":[]}",
        "{\"questionsAndAnswers\":{}}",
        "{\"questionsAndAnswers\":[null]}",
        "{\"questionsAndAnswers\":[{\"question\":\"Q\",\"answer\":4}]}",
        "{\"questionsAndAnswers\":[{\"question\":\" \",\"answer\":\"A\"}]}",
        "{\"questionsAndAnswers\":[{\"question\":\"" + "q".repeat(501) + "\",\"answer\":\"A\"}]}",
        "{\"questionsAndAnswers\":[{\"question\":\"Q\",\"answer\":\"" + "a".repeat(1_001) + "\"}]}",
        "{\"questionsAndAnswers\":[" + "{\"question\":\"Q\",\"answer\":\"A\"},".repeat(4)
            + "{\"question\":\"Q\",\"answer\":\"A\"}]}")) {
      when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(output);
      assertThatThrownBy(() -> enricher.enrich(List.of(new IndexingChunk(0, "Evidence"))))
          .as(output.substring(0, Math.min(output.length(), 80)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("invalid structured output");
    }
  }
}
