package com.begics.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.anyString;

import com.begics.rag.generation.ChatModel;
import org.junit.jupiter.api.Test;

class HypotheticalQueryPreparationTest {
  @Test
  void returnsCleanModelGeneratedTextForEmbeddingAndFallsBackToTheRealQueryWhenBlank() {
    ChatModel chat = mock(ChatModel.class);
    when(chat.answer(anyString(), anyString())).thenReturn("A useful passage\u200B.", "  ");
    var preparation = new HypotheticalQueryPreparation(chat);

    assertThat(preparation.embeddingText("Original question", "keyword query"))
        .isEqualTo("A useful passage.");
    assertThat(preparation.embeddingText("Original question", "keyword query")).isEqualTo("keyword query");

    verify(chat, times(2)).answer(anyString(), contains("Original question\nSearch query:\nkeyword query"));
  }
}