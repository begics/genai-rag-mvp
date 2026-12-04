package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

class InfomaniakStreamingAnswerTest {
  private final ProviderTextRedactor redactor = new ProviderTextRedactor();
  private final Prompt prompt = InfomaniakAiModels.groundedAnswerPrompt("Who is the contact?", "passage");

  @Test
  void reportsTheAnswerInPiecesAndNeverShowsAnAddressSplitAcrossChunksUnredacted() {
    List<String> pieces = new ArrayList<>();
    ChatModel model = streaming(Flux.just(
        chunk("The contact"), chunk(" is orbit.syn"), new ChatResponse(List.of()), chunk("thetic@example.test"),
        chunk(" for now.")));

    String answer = InfomaniakAiModels.streamAnswer(model, prompt, redactor, pieces::add);

    assertThat(answer).isEqualTo("The contact is [REDACTED_EMAIL] for now.");
    assertThat(String.join("", pieces)).isEqualTo(answer);
    assertThat(pieces).hasSizeGreaterThan(2).noneMatch(piece -> piece.contains("orbit") || piece.contains("@"));
  }

  @Test
  void cancelsTheProviderCallWhenTheListenerFails() {
    AtomicBoolean cancelled = new AtomicBoolean();
    ChatModel model = streaming(Flux.just(chunk("First "), chunk("second "), chunk("third "))
        .concatWith(Flux.never())
        .doOnCancel(() -> cancelled.set(true)));

    assertThatThrownBy(() -> InfomaniakAiModels.streamAnswer(model, prompt, redactor, piece -> {
      throw new IllegalStateException("reader left");
    })).isInstanceOf(IllegalStateException.class).hasMessage("reader left");
    assertThat(cancelled).isTrue();
  }

  @Test
  void passesProviderFailuresOn() {
    ChatModel model = streaming(Flux.concat(
        Flux.just(chunk("Partial ")), Flux.error(new IllegalStateException("provider failed"))));

    assertThatThrownBy(() -> InfomaniakAiModels.streamAnswer(model, prompt, redactor, piece -> {}))
        .hasMessageContaining("provider failed");
  }

  @Test
  void observesUsageFromAChunkWithoutGeneratedText() {
    List<Usage> observed = new ArrayList<>();
    Usage usage = new DefaultUsage(11, 7, 18);
    ChatResponse last = new ChatResponse(List.of(), ChatResponseMetadata.builder().usage(usage).build());

    String answer = InfomaniakAiModels.streamAnswer(
        streaming(Flux.just(chunk("answer"), last)), prompt, redactor, piece -> {}, observed::add);

    assertThat(answer).isEqualTo("answer");
    assertThat(observed).containsExactly(usage);
  }

  @Test
  void doesNotReportSpringAiSyntheticZeroUsageAsProviderUsage() {
    List<Usage> observed = new ArrayList<>();
    Usage syntheticZero = new DefaultUsage(0, 0, 0, new Object());
    var metadata = ChatResponseMetadata.builder().usage(syntheticZero).build();
    ChatResponse text = new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))), metadata);
    ChatResponse last = new ChatResponse(List.of(), metadata);

    String answer = InfomaniakAiModels.streamAnswer(
        streaming(Flux.just(text, last)), prompt, redactor, piece -> {}, observed::add);

    assertThat(answer).isEqualTo("answer");
    assertThat(observed).isEmpty();
  }

  private static ChatResponse chunk(String text) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
  }

  private static ChatModel streaming(Flux<ChatResponse> chunks) {
    return new ChatModel() {
      @Override
      public ChatResponse call(Prompt prompt) {
        throw new AssertionError("the streaming call must be used");
      }

      @Override
      public Flux<ChatResponse> stream(Prompt prompt) {
        return chunks;
      }
    };
  }
}
