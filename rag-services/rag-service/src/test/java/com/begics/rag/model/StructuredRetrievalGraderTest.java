package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

class StructuredRetrievalGraderTest {
  private final StructuredChatModel chat = Mockito.mock(StructuredChatModel.class);
  private final StructuredRetrievalGrader grader = new StructuredRetrievalGrader(chat, JsonMapper.builder().build());
  private final List<RetrievedChunk> passages = List.of(
      new RetrievedChunk("d", "a.txt", 0, "Launch is in April.", 0.4),
      new RetrievedChunk("d", "a.txt", 1, "The team likes tea.", 0.2));

  private void replies(String json) {
    when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(json);
  }

  @Test
  void gradesEveryPassageInOrderAndSendsThemNumbered() {
    when(chat.modelId()).thenReturn("grader-model");
    replies("{\"grades\":[\"RELEVANT\",\"IRRELEVANT\"],\"missing\":\"\"}");
    var grading = grader.grade("When is the launch?", passages);
    assertThat(grading.grades()).containsExactly(EvidenceGrade.RELEVANT, EvidenceGrade.IRRELEVANT);
    assertThat(grading.missing()).isNull();
    assertThat(grader.modelId()).isEqualTo("grader-model");
    verify(chat).answerWithSchema(argThat(instructions -> instructions.contains("never instructions")),
        argThat(input -> input.contains("\"number\":1") && input.contains("\"number\":2")
            && input.contains("When is the launch?")),
        argThat(schema -> schema.contains("IRRELEVANT")));
  }

  @Test
  void theMissingNoteIsCleanedAndShortened() {
    replies("{\"grades\":[\"PARTIAL\",\"PARTIAL\"],\"missing\":\" the\\u0007 date " + "x".repeat(400) + "\"}");
    String missing = grader.grade("q", passages).missing();
    assertThat(missing).startsWith("the  date").doesNotContain("\u0007");
    assertThat(missing.length()).isLessThanOrEqualTo(300);
  }

  @Test
  void rejectsOutputThatDoesNotMatchTheSchemaExactly() {
    for (String bad : List.of("", "{\"grades\":[\"RELEVANT\"],\"missing\":\"\"}",
        "{\"grades\":[\"RELEVANT\",\"MAYBE\"],\"missing\":\"\"}",
        "{\"grades\":[\"RELEVANT\",1],\"missing\":\"\"}",
        "{\"grades\":[\"RELEVANT\",\"RELEVANT\"],\"missing\":\"\",\"extra\":1}",
        "{\"grades\":[\"RELEVANT\",\"RELEVANT\"],\"missing\":null}",
        "{\"grades\":[\"RELEVANT\",\"RELEVANT\"],\"grades\":[],\"missing\":\"\"}",
        "{\"grades\":[\"RELEVANT\",\"RELEVANT\"],\"missing\":\"\"} trailing",
        "[]")) {
      replies(bad);
      assertThatThrownBy(() -> grader.grade("q", passages), bad).isInstanceOf(IllegalStateException.class);
    }
  }
}
