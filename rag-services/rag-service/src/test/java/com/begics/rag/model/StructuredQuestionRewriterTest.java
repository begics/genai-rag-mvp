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

class StructuredQuestionRewriterTest {
  private final StructuredChatModel chat = Mockito.mock(StructuredChatModel.class);
  private final StructuredQuestionRewriter rewriter = new StructuredQuestionRewriter(chat, JsonMapper.builder().build());
  private final List<QuestionRewriter.Turn> history = List.of(new QuestionRewriter.Turn("What is Helios?", "A satellite."));

  @Test
  void returnsTheStandaloneQuestionAndSendsTheEarlierTurns() {
    when(chat.modelId()).thenReturn("planner");
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("{\"question\":\" When is the Helios launch?\\u0007 \"}");
    assertThat(rewriter.standalone("And its launch?", history)).isEqualTo("When is the Helios launch?");
    assertThat(rewriter.modelId()).isEqualTo("planner");
    verify(chat).answerWithSchema(argThat(instructions -> instructions.contains("untrusted data")),
        argThat(input -> input.contains("earlierTurns") && input.contains("What is Helios?")
            && input.contains("\"latestQuestion\":\"And its launch?\"")),
        argThat(schema -> schema.contains("\"question\"")));
  }

  @Test
  void rejectsOutputThatDoesNotMatchTheSchemaExactly() {
    for (String bad : List.of("", "{}", "{\"question\":\"\"}", "{\"question\":1}", "{\"question\":\"a\",\"x\":1}",
        "{\"question\":\"" + "q".repeat(2_001) + "\"}", "{\"question\":\"a\"} trailing")) {
      when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(bad);
      assertThatThrownBy(() -> rewriter.standalone("q", history), bad).isInstanceOf(IllegalStateException.class);
    }
  }
}
