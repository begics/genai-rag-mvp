package com.begics.rag.generation;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.store.NoopImprovementStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GroundedGeneratorTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final List<RetrievedChunk> CHUNKS = List.of(
      new RetrievedChunk("doc-1", "manuals/pump.pdf", 0, "Reset the pump.", 0.9),
      new RetrievedChunk("doc-2", "faq.md", 2, "Check the fuse.", 0.8));

  private final List<String> prompts = new ArrayList<>();
  private final List<String> contexts = new ArrayList<>();
  private final ChatModel chat = (question, context) -> {
    prompts.add(question);
    contexts.add(context);
    return "Reset it.";
  };
  private final AssistantPrompt prompt = new AssistantPrompt(new NoopImprovementStore());
  private final RagQueryCache cache = new RagQueryCache(100, Duration.ofMinutes(5), new SimpleMeterRegistry());

  @Test
  void answersFromContextAndCachesGroundedAnswer() {
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop());
    var request = new GenerationRequest("How do I reset?", "summary", WORKSPACE, CHUNKS);

    GenerationResult first = generator.generate(request);
    GenerationResult second = generator.generate(request);

    assertThat(first.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(first.response().answer()).isEqualTo("Reset it.");
    assertThat(first.response().sources()).extracting(source -> source.source())
        .containsExactly("pump.pdf", "faq.md");
    assertThat(prompts).singleElement().asString()
        .startsWith("Summarize only the retrieved source passages").endsWith("Question: How do I reset?");
    assertThat(contexts).containsExactly("Reset the pump.\nCheck the fuse.\n");
    assertThat(second.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    assertThat(second.response()).isEqualTo(first.response());
  }

  @Test
  void reportsTheDraftBeforeGroundingAndNothingForACachedAnswer() {
    List<String> events = new ArrayList<>();
    ChatModel streaming = new ChatModel() {
      @Override
      public String answer(String question, String context) {
        throw new AssertionError("the streaming variant must be used");
      }

      @Override
      public String answer(String question, String context, java.util.function.Consumer<String> onText) {
        onText.accept("Reset ");
        onText.accept("it.");
        return "Reset it.";
      }
    };
    var generator = new GroundedGenerator(streaming, (q, a, c) -> {
      events.add("grounding");
      return true;
    }, cache, prompt, OpenTelemetry.noop());
    var request = new GenerationRequest("How do I reset?", null, WORKSPACE, CHUNKS);

    GenerationResult first = generator.generate(request, text -> events.add("draft:" + text));
    GenerationResult second = generator.generate(request, text -> events.add("draft:" + text));

    assertThat(first.response().answer()).isEqualTo("Reset it.");
    assertThat(second.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    assertThat(events).containsExactly("draft:Reset ", "draft:it.", "grounding");
  }

  @Test
  void returnsFallbackAndSkipsCacheWhenAnswerIsUngrounded() {
    var generator = new GroundedGenerator(chat, (q, a, c) -> false, cache, prompt, OpenTelemetry.noop());
    var request = new GenerationRequest("How do I reset?", null, WORKSPACE, CHUNKS);

    GenerationResult first = generator.generate(request);
    GenerationResult second = generator.generate(request);

    assertThat(first.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(first.response().answer()).isEqualTo(GroundedGenerator.UNGROUNDED_ANSWER);
    assertThat(first.response().sources()).hasSize(2);
    assertThat(second.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(prompts).hasSize(2);
  }
}
