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

class StructuredFollowUpWriterTest {
  private final StructuredChatModel chat = Mockito.mock(StructuredChatModel.class);
  private final StructuredFollowUpWriter writer = new StructuredFollowUpWriter(chat, JsonMapper.builder().build());

  @Test
  void returnsUpToThreeCleanDistinctQuestionsAndSendsQuestionAndAnswerAsData() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn("""
        {"questions":[" Who runs the clinic?\\u0007 ","When does it close?","who runs the clinic?","",
         "What does a visit cost?","Is there parking?"]}""");

    assertThat(writer.suggest("When does the clinic open?", "It opens at eight [1]."))
        .containsExactly("Who runs the clinic?", "When does it close?", "What does a visit cost?");
    verify(chat).answerWithSchema(argThat(instructions -> instructions.contains("untrusted data")
            && instructions.contains("same language")),
        argThat(input -> input.contains("\"question\":\"When does the clinic open?\"")
            && input.contains("\"answer\":\"It opens at eight [1].\"")),
        argThat(schema -> schema.contains("\"questions\"") && schema.contains("\"maxItems\":3")));
  }

  @Test
  void dropsQuestionsThatAreTooLongAndRejectsOutputOutsideTheSchema() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("{\"questions\":[\"" + "q".repeat(301) + "\",\"Short?\"]}");
    assertThat(writer.suggest("q", "a")).containsExactly("Short?");

    for (String bad : List.of("", "{}", "{\"questions\":\"x\"}", "{\"questions\":[1]}", "{\"questions\":[],\"x\":1}",
        "{\"questions\":[]} trailing")) {
      when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(bad);
      assertThatThrownBy(() -> writer.suggest("q", "a"), bad).isInstanceOf(IllegalStateException.class);
    }
  }
}
