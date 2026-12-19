package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

class StructuredQueryRewriterTest {
  private final StructuredChatModel chat = Mockito.mock(StructuredChatModel.class);
  private final StructuredQueryRewriter rewriter = new StructuredQueryRewriter(chat, JsonMapper.builder().build());

  @Test
  void returnsTheProposedQueriesAndTellsTheModelWhatWasSearchedAndWhatWasMissing() {
    when(chat.modelId()).thenReturn("planner-model");
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("{\"searchQueries\":[\"launch schedule\",\"go-live date\"]}");
    assertThat(rewriter.rewrite("When is the launch?", List.of("When is the launch?"), "the date"))
        .containsExactly("launch schedule", "go-live date");
    assertThat(rewriter.modelId()).isEqualTo("planner-model");
    verify(chat).answerWithSchema(argThat(instructions -> instructions.contains("Do not repeat the previous queries")),
        argThat(input -> input.contains("previousQueries") && input.contains("the date")),
        argThat(schema -> schema.contains("maxItems\":3")));
  }

  @Test
  void rejectsOutputThatDoesNotMatchTheSchemaExactly() {
    for (String bad : List.of("", "{\"searchQueries\":[]}", "{\"searchQueries\":[\"a\",\"b\",\"c\",\"d\"]}",
        "{\"searchQueries\":[1]}", "{\"searchQueries\":\"a\"}", "{\"searchQueries\":[\"a\"],\"x\":1}",
        "{\"searchQueries\":[\"a\"]} trailing")) {
      when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(bad);
      assertThatThrownBy(() -> rewriter.rewrite("q", List.of(), null), bad).isInstanceOf(IllegalStateException.class);
    }
  }
}
