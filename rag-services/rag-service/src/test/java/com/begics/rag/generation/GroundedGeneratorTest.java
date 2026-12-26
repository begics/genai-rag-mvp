package com.begics.rag.generation;

import com.begics.rag.contract.ApiModels;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.store.NoopImprovementStore;
import com.begics.rag.store.DocumentStatisticsStore;
import com.begics.rag.observability.QueryDiagnosticContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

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
  void recordsPrivateEvidenceDraftFinalAndFreshCacheCorrelation() {
    List<GroundedGenerator.Diagnostic> records = new ArrayList<>();
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS, null, 123L, 45L);
    var first = generator.generate(request, ignored -> {});
    var cached = generator.generate(request, ignored -> {});
    assertThat(records).hasSize(2);
    assertThat(records.getFirst().workspaceId()).isEqualTo(WORKSPACE);
    assertThat(records.getFirst().effectiveQuestion()).contains("How?");
    assertThat(records.getFirst().context()).contains("Reset the pump.");
    assertThat(records.getFirst().retrievedChunks()).isEqualTo(CHUNKS);
    assertThat(records.getFirst().draft()).isEqualTo("Reset it.");
    assertThat(records.getFirst().verification()).isEqualTo("ACCEPTED_NOT_PROOF_OF_CORRECTNESS");
    assertThat(records.getLast().verification()).isEqualTo("CACHE_HIT_NO_NEW_VERIFICATION");
    assertThat(records.getFirst().answerDurationMs()).isNotNull().isGreaterThanOrEqualTo(0);
    assertThat(records.getFirst().groundingDurationMs()).isNotNull().isGreaterThanOrEqualTo(0);
    assertThat(records.getFirst().searchDurationMs()).isEqualTo(123);
    assertThat(records.getFirst().rerankDurationMs()).isEqualTo(45);
    assertThat(records.getLast().searchDurationMs()).isEqualTo(123);
    assertThat(records.getLast().answerDurationMs()).isNull();
    assertThat(records.getLast().groundingDurationMs()).isNull();
    var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
    assertThat(mapper.readTree(mapper.writeValueAsString(records.getFirst())).path("schemaVersion").asInt())
        .isEqualTo(3);
    assertThat(cached.response().executionMetadata().diagnosticId())
        .isNotNull().isNotEqualTo(first.response().executionMetadata().diagnosticId());
  }

  /** A document deleted between retrieval and generation used to fail the query with a 500. */
  @Test
  void aDocumentDeletedAfterRetrievalIsLeftOutInsteadOfFailingTheQuery() {
    UUID kept = UUID.randomUUID();
    UUID deleted = UUID.randomUUID();
    var store = org.mockito.Mockito.mock(com.begics.rag.store.DocumentStatisticsStore.class);
    org.mockito.Mockito.when(store.findAll(org.mockito.ArgumentMatchers.eq(WORKSPACE), org.mockito.ArgumentMatchers.any()))
        .thenReturn(Map.of(kept, new com.begics.rag.store.DocumentStatisticsStore.Statistics(
            100L, 80L, 15L, 1, 0, null, null)));
    List<RetrievedChunk> chunks = List.of(new RetrievedChunk(kept.toString(), "kept.pdf", 0, "Reset the pump.", 0.9),
        new RetrievedChunk(deleted.toString(), "deleted.pdf", 0, "Secret removed text.", 0.8));
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop(),
        (workspace, retrieved) -> GroundedGenerator.loadStatistics(store, workspace, retrieved));

    var answer = generator.generate(new GenerationRequest("How?", null, WORKSPACE, chunks));

    assertThat(answer.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(contexts.getLast()).contains("Reset the pump.").doesNotContain("Secret removed text.");
    assertThat(answer.response().sources()).extracting(ApiModels.SourceReference::source).containsExactly("kept.pdf");

    // Every retrieved document deleted: no model call, the usual "not supported" answer.
    org.mockito.Mockito.when(store.findAll(org.mockito.ArgumentMatchers.eq(WORKSPACE), org.mockito.ArgumentMatchers.any()))
        .thenReturn(Map.of());
    int calls = prompts.size();
    var none = generator.generate(new GenerationRequest("Why?", null, WORKSPACE, chunks));
    assertThat(none.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(prompts).hasSize(calls);
  }

  /** A failed diagnostics write (a database hiccup) must not turn a paid, verified answer into an error. */
  @Test
  void aFailingDiagnosticsWriteNeitherFailsNorUncachesAVerifiedAnswer() {
    var meters = new SimpleMeterRegistry();
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop(),
        (workspace, chunks) -> Map.of(), diagnostic -> { throw new IllegalStateException("database unavailable"); },
        meters);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);

    var first = generator.generate(request, ignored -> {});
    var second = generator.generate(request, ignored -> {});

    assertThat(first.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(first.response().answer()).isEqualTo("Reset it.");
    assertThat(second.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    assertThat(prompts).hasSize(1);
    assertThat(meters.counter("rag.diagnostics.failures").count()).isEqualTo(2.0);
  }

  @Test
  void recordsOneTimerPerQueryStageAndSkipsGenerationOnACacheHit() {
    var meters = new SimpleMeterRegistry();
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), null, meters);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);

    generator.generate(request, ignored -> {});
    generator.generate(request, ignored -> {});

    for (String stage : List.of("statistics", "prompt", "answer_cache")) {
      assertThat(meters.get("rag.query.stage.duration").tag("stage", stage).timer().count())
          .as(stage).isEqualTo(2);
    }
    for (String stage : List.of("answer", "grounding")) {
      assertThat(meters.get("rag.query.stage.duration").tag("stage", stage).timer().count())
          .as(stage).isEqualTo(1);
    }
  }

  @Test
  void recordsOnlyCurrentQueryPlannerMetadataInFreshAndCachedDiagnostics() {
    List<GroundedGenerator.Diagnostic> records = new ArrayList<>();
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);
    try (var ignored = QueryDiagnosticContext.open()) {
      QueryDiagnosticContext.plannerCompleted("planner-test", 42);
      generator.generate(request, draft -> {});
      generator.generate(request, draft -> {});
    }
    generator.generate(request, draft -> {});
    assertThat(records).hasSize(3);
    assertThat(records.get(0).plannerDurationMs()).isEqualTo(42);
    assertThat(records.get(1).plannerModelId()).isEqualTo("planner-test");
    assertThat(records.get(1).plannerDurationMs()).isEqualTo(42);
    assertThat(records.get(2).plannerDurationMs()).isNull();
    assertThat(records.get(2).plannerModelId()).isNull();
  }

  @Test
  void aRejectedDraftIsAnsweredOnceMoreWithTheStricterInstructionAndAcceptedIfSupported() {
    List<GroundedGenerator.Diagnostic> records = new ArrayList<>();
    var meters = new SimpleMeterRegistry();
    List<String> checked = new ArrayList<>();
    ChatModel twoDrafts = (question, context) -> {
      prompts.add(question);
      return prompts.size() == 1 ? "It was invented in 1850." : "Reset the pump [1].";
    };
    var generator = new GroundedGenerator(twoDrafts, (q, a, c) -> {
      checked.add(a);
      return a.startsWith("Reset");
    }, cache, prompt, OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add, meters, true);
    List<String> streamed = new ArrayList<>();
    var result = generator.generate(new GenerationRequest("How?", null, WORKSPACE, CHUNKS), streamed::add);
    assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(result.response().answer()).isEqualTo("Reset the pump [1].");
    assertThat(result.response().executionMetadata().grounding()).isEqualTo("SUPPORTED");
    assertThat(result.response().executionMetadata().groundingRetry()).isEqualTo("ACCEPTED");
    assertThat(prompts.get(1)).startsWith(GroundedGenerator.STRICT_RETRY).endsWith(prompts.get(0));
    assertThat(checked).containsExactly("It was invented in 1850.", "Reset the pump [1].");
    assertThat(streamed).containsExactly("It was invented in 1850.");
    assertThat(records.getFirst().verification()).isEqualTo("ACCEPTED_AFTER_RETRY_NOT_PROOF_OF_CORRECTNESS");
    assertThat(records.getFirst().draft()).isEqualTo("Reset the pump [1].");
    assertThat(meters.counter("rag.grounding.retries", "outcome", "accepted").count()).isEqualTo(1.0);
    var cached = generator.generate(new GenerationRequest("How?", null, WORKSPACE, CHUNKS));
    assertThat(cached.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    // A cache hit keeps what is known about the cached answer, such as that it needed the retry.
    assertThat(cached.response().executionMetadata().groundingRetry()).isEqualTo("ACCEPTED");
    assertThat(cached.response().executionMetadata().answerModelId())
        .isEqualTo(result.response().executionMetadata().answerModelId());
  }

  @Test
  void theRetryPromptVariantAsksForSupportingQuotesFirst() {
    ChatModel twoDrafts = (question, context) -> {
      prompts.add(question);
      return prompts.size() == 1 ? "It was invented in 1850." : "Reset the pump [1].";
    };
    var generator = new GroundedGenerator(twoDrafts, (q, a, c) -> a.startsWith("Reset"), cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), null, new SimpleMeterRegistry(), true,
        GroundedGenerator.QUOTE_FIRST_RETRY, false);

    var result = generator.generate(new GenerationRequest("How?", null, WORKSPACE, CHUNKS), piece -> { });

    assertThat(result.response().answer()).isEqualTo("Reset the pump [1].");
    assertThat(prompts.get(1)).startsWith(GroundedGenerator.QUOTE_FIRST_RETRY).endsWith(prompts.get(0));
    assertThat(GroundedGenerator.QUOTE_FIRST_RETRY).contains("word for word").isNotEqualTo(GroundedGenerator.STRICT_RETRY);
  }

  /** The retry prompt decides which answer is cached, so generators with different prompts must not share answers. */
  @Test
  void answersFromDifferentRetryPromptsAreCachedSeparately() {
    ChatModel twoDrafts = (question, context) -> {
      prompts.add(question);
      return question.startsWith(GroundedGenerator.STRICT_RETRY) || question.startsWith(GroundedGenerator.QUOTE_FIRST_RETRY)
          ? "Reset the pump [1]." : "It was invented in 1850.";
    };
    var strict = new GroundedGenerator(twoDrafts, (q, a, c) -> a.startsWith("Reset"), cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), null, new SimpleMeterRegistry(), true,
        GroundedGenerator.STRICT_RETRY, false);
    var quoteFirst = new GroundedGenerator(twoDrafts, (q, a, c) -> a.startsWith("Reset"), cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), null, new SimpleMeterRegistry(), true,
        GroundedGenerator.QUOTE_FIRST_RETRY, false);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);

    assertThat(strict.generate(request).outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(quoteFirst.generate(request).outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(quoteFirst.generate(request).outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
  }

  private GroundedGenerator citedFirst(ChatModel model, com.begics.rag.generation.GroundingVerifier verifier) {
    return new GroundedGenerator(model, verifier, cache, prompt, OpenTelemetry.noop(),
        (workspace, chunks) -> Map.of(), null, new SimpleMeterRegistry(), false, GroundedGenerator.STRICT_RETRY, true);
  }

  @Test
  void citedFirstChecksADraftAgainstOnlyThePassagesItCites() {
    List<String> checkedAgainst = new ArrayList<>();
    var generator = citedFirst((question, context) -> "Check the fuse [2].", (q, a, c) -> checkedAgainst.add(c));

    var result = generator.generate(new GenerationRequest("How?", null, WORKSPACE, CHUNKS));

    assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(checkedAgainst).singleElement().asString()
        .startsWith("[2] Check the fuse.").doesNotContain("Reset the pump.");
  }

  @Test
  void aPassageOfAReplacedVersionIsLabelledForTheAnswerAndTheCheck() {
    List<String> contexts = new ArrayList<>();
    var chunks = List.of(
        new RetrievedChunk(UUID.randomUUID().toString(), "v3.txt", 0, "CHF 40.", 0.9, null, null, "", "", true),
        new RetrievedChunk(UUID.randomUUID().toString(), "v4.txt", 0, "CHF 55.", 0.8, null, null, "", "", false));
    var generator = citedFirst((question, context) -> {
      contexts.add(context);
      return "It was CHF 40 [1].";
    }, (q, a, c) -> contexts.add(c));

    generator.generate(new GenerationRequest("What changed?", null, WORKSPACE, chunks));

    assertThat(contexts).hasSize(2).allSatisfy(context ->
        assertThat(context).contains("CHF 40.\n" + GroundedGenerator.REPLACED_NOTE));
    assertThat(contexts.getFirst()).containsOnlyOnce(GroundedGenerator.REPLACED_NOTE);
  }

  @Test
  void citedFirstChecksAgainstAllPassagesBeforeItRejectsADraft() {
    List<String> checkedAgainst = new ArrayList<>();
    var generator = citedFirst((question, context) -> "Check the fuse [2]. Reset the pump.", (q, a, c) -> {
      checkedAgainst.add(c);
      return c.contains("Reset the pump.");
    });

    var result = generator.generate(new GenerationRequest("How?", null, WORKSPACE, CHUNKS));

    assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(checkedAgainst).hasSize(2);
  }

  @Test
  void citedFirstUsesAllPassagesWhenADraftCitesNoneOrAllOfThem() {
    for (String draft : List.of("Reset it.", "Reset it [7].", "Reset it [1][2].")) {
      List<String> checkedAgainst = new ArrayList<>();
      citedFirst((question, context) -> draft, (q, a, c) -> !checkedAgainst.add(c))
          .generate(new GenerationRequest("How? " + draft, null, WORKSPACE, CHUNKS));
      assertThat(checkedAgainst).as(draft).singleElement().asString()
          .contains("Reset the pump.").contains("Check the fuse.");
    }
  }

  @Test
  void aRetryThatIsAlsoRejectedAbstainsAndNothingIsCached() {
    var meters = new SimpleMeterRegistry();
    var generator = new GroundedGenerator(chat, (q, a, c) -> false, cache, prompt, OpenTelemetry.noop(),
        (workspace, chunks) -> Map.of(), null, meters, true);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);
    var result = generator.generate(request);
    assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(result.response().executionMetadata().groundingRetry()).isEqualTo("REJECTED");
    assertThat(prompts).hasSize(2);
    assertThat(meters.counter("rag.grounding.retries", "outcome", "rejected").count()).isEqualTo(1.0);
    assertThat(generator.generate(request).outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(prompts).hasSize(4);
  }

  @Test
  void withoutTheRetrySettingARejectedDraftAbstainsAtOnce() {
    var generator = new GroundedGenerator(chat, (q, a, c) -> false, cache, prompt, OpenTelemetry.noop(),
        (workspace, chunks) -> Map.of(), null, new SimpleMeterRegistry(), false);
    var result = generator.generate(new GenerationRequest("How?", null, WORKSPACE, CHUNKS));
    assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(result.response().executionMetadata().groundingRetry()).isNull();
    assertThat(prompts).hasSize(1);
  }

  @Test
  void neighbouringPassagesAreGivenToTheModelButSourcesKeepTheHitAlone() {
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop());
    var hit = new RetrievedChunk("doc-1", "manuals/pump.pdf", 3, "Reset the pump.", 0.9)
        .withNeighbours("Unplug it first.", "Wait ten seconds.");
    var result = generator.generate(new GenerationRequest("How?", null, WORKSPACE, List.of(hit)));
    assertThat(contexts.getFirst()).startsWith("[1] Unplug it first.\nReset the pump.\nWait ten seconds.\n");
    assertThat(result.response().sources().getFirst().excerpt()).isEqualTo("Reset the pump.");
    assertThat(hit.withScore(0.1).before()).isEqualTo("Unplug it first.");
    assertThat(hit.withScore(0.1).score()).isEqualTo(0.1);
    assertThat(new RetrievedChunk("d", "s", 0, "only", 1).contextContent()).isEqualTo("only");

    var withStatistics = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop(),
        (workspace, chunks) -> Map.of("doc-1", new ApiModels.DocumentStatisticsEvidence(10L, 8L, 2L, 1, 0, 0, null)));
    withStatistics.generate(new GenerationRequest("How else?", null, WORKSPACE, List.of(hit)));
    assertThat(contexts.getLast()).startsWith("[1] Unplug it first.\nReset the pump.\nWait ten seconds.\nDocument ID: doc-1");
  }

  @Test
  void recordsRejectedDraftAndProviderFailureWithoutReplacingTheError() {
    List<GroundedGenerator.Diagnostic> records = new ArrayList<>();
    var generator = new GroundedGenerator(chat, (q, a, c) -> false, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add);
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);
    generator.generate(request, ignored -> {});
    assertThat(records.getFirst().verification()).isEqualTo("REJECTED");
    assertThat(records.getFirst().response().answer()).isEqualTo(GroundedGenerator.UNGROUNDED_ANSWER);
    RuntimeException failure = new IllegalStateException("private provider details");
    ChatModel failing = (q, c) -> { throw failure; };
    var broken = new GroundedGenerator(failing, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add);
    assertThatThrownBy(() -> broken.generate(request, ignored -> {})).isSameAs(failure);
    assertThat(records.getLast().errorType()).isEqualTo(IllegalStateException.class.getName());
    assertThat(records.getLast().verification()).isEqualTo("ERROR");
    assertThat(records.getLast().answerDurationMs()).isNotNull();
    assertThat(records.getLast().groundingDurationMs()).isNull();
    var verifierFailure = new IllegalStateException("verifier failed");
    var brokenVerifier = new GroundedGenerator(chat, (q, a, c) -> { throw verifierFailure; }, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add);
    assertThatThrownBy(() -> brokenVerifier.generate(request, ignored -> {})).isSameAs(verifierFailure);
    assertThat(records.getLast().answerDurationMs()).isNotNull();
    assertThat(records.getLast().groundingDurationMs()).isNotNull();
  }

  @Test
  void associatesOnlySuccessfullyPersistedFailureDiagnosticsWithTheRequest() {
    List<GroundedGenerator.Diagnostic> records = new ArrayList<>();
    var failure = new IllegalStateException("provider error");
    ChatModel failing = (q, c) -> { throw failure; };
    var request = new GenerationRequest("How?", null, WORKSPACE, CHUNKS);
    var generator = new GroundedGenerator(failing, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), records::add);
    try (var context = QueryDiagnosticContext.open()) {
      assertThatThrownBy(() -> generator.generate(request, ignored -> {})).isSameAs(failure);
      assertThat(context.diagnosticId()).isEqualTo(records.getFirst().id());
    }
    var unpersisted = new GroundedGenerator(failing, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), (workspace, chunks) -> Map.of(), ignored -> { throw new IllegalStateException(); });
    try (var context = QueryDiagnosticContext.open()) {
      assertThatThrownBy(() -> unpersisted.generate(request, ignored -> {})).isSameAs(failure);
      assertThat(context.diagnosticId()).isNull();
    }
  }

  @Test
  void neverReturnsOrCachesHallucinatedFinalAnswersAcrossNegativeCasesAndModels() {
    List<String> drafts = List.of(
        "The founder is Alice.", "The launch was approved on 2041-08-12.",
        "The password is PASSWORDSENTINEL.", "The profit margin is 42%.",
        "The Paris office closed in 2039.", "The unknown currency is CHF.",
        "No founder is documented, but Alice probably founded it.",
        "I don't know. Its budget is CHF 900000.");
    for (String model : List.of("gemma-test-double", "ministral-test-double")) {
      for (String draft : drafts) {
        ChatModel selected = mock(ChatModel.class);
        when(selected.modelId()).thenReturn(model);
        when(selected.answer(anyString(), anyString(), any())).thenAnswer(call -> {
          java.util.function.Consumer<String> onDraft = call.getArgument(2);
          onDraft.accept(draft);
          return draft;
        });
        GroundingVerifier verifier = mock(GroundingVerifier.class);
        when(verifier.modelId()).thenReturn("verifier-test-double");
        when(verifier.isGrounded(anyString(), eq(draft), anyString())).thenReturn(false);
        var localCache = new RagQueryCache(100, Duration.ofMinutes(5), new SimpleMeterRegistry());
        var generator = new GroundedGenerator(selected, verifier, localCache, prompt, OpenTelemetry.noop());
        var request = new GenerationRequest("Unsupported detail " + draft, null, WORKSPACE, CHUNKS);
        for (int repeat = 0; repeat < 2; repeat++) {
          var result = generator.generate(request, ignored -> {});
          assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
          assertThat(result.response().answer()).isEqualTo(GroundedGenerator.UNGROUNDED_ANSWER);
          assertThat(result.response().executionMetadata().answerCacheHit()).isFalse();
        }
        verify(verifier, times(2)).isGrounded(anyString(), eq(draft), anyString());
        verify(selected, times(2)).answer(anyString(), anyString(), any());
      }
    }
  }

  @Test
  void usesTheConfiguredAnswerModelAndReusesItsGroundedAnswerFromCache() {
    List<String> calls = new ArrayList<>();
    ChatModel configured = new ChatModel() {
      public String modelId() { return "deployment-answer-model"; }
      public String answer(String q, String c) { calls.add("answer"); return "grounded answer"; }
    };
    GroundingVerifier verifier = new GroundingVerifier() {
      public String modelId() { return "grounding-model"; }
      public boolean isGrounded(String q, String a, String c) { return true; }
    };
    var generator = new GroundedGenerator(configured, verifier, cache, prompt, OpenTelemetry.noop());
    var request = new GenerationRequest("Question?", null, WORKSPACE, CHUNKS);
    GenerationResult answer = generator.generate(request);
    GenerationResult cached = generator.generate(request);

    assertThat(answer.response().answer()).isEqualTo("grounded answer");
    assertThat(answer.response().executionMetadata()).isEqualTo(
        new com.begics.rag.contract.ApiModels.ExecutionMetadata(
            "deployment-answer-model", null, "grounding-model", false, null, null, "SUPPORTED"));
    assertThat(cached.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    assertThat(cached.response().executionMetadata()).isEqualTo(
        new com.begics.rag.contract.ApiModels.ExecutionMetadata(
            "deployment-answer-model", null, "grounding-model", true, null, null, "REUSED"));
    assertThat(calls).containsExactly("answer");
  }

  @Test
  void regenerateSkipsTheCachedAnswerAndReplacesIt() {
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop());
    var request = new GenerationRequest("How do I reset?", "summary", WORKSPACE, CHUNKS);
    generator.generate(request);
    var fresh = new GenerationRequest("How do I reset?", "summary", WORKSPACE, CHUNKS, null, null, null, true);
    GenerationResult regenerated = generator.generate(fresh);
    assertThat(regenerated.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(regenerated.response().executionMetadata().answerCacheHit()).isFalse();
    assertThat(prompts).hasSize(2);
    assertThat(generator.generate(request).outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
  }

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
    assertThat(contexts).containsExactly(
        "[1] Reset the pump.\n[2] Check the fuse.\n" + GroundedGenerator.CITATION_RULE);
    assertThat(first.response().executionMetadata().grounding()).isEqualTo("SUPPORTED");
    assertThat(first.response().executionMetadata().groundingRetry()).isNull();
    assertThat(second.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    assertThat(second.response().answer()).isEqualTo(first.response().answer());
    assertThat(second.response().sources()).isEqualTo(first.response().sources());
    assertThat(second.response().executionMetadata().answerCacheHit()).isTrue();
    assertThat(second.response().executionMetadata().grounding()).isEqualTo("REUSED");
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
  void stripsHiddenCharactersFromGeneratedDraftsAndFinalAnswers() {
    ChatModel hiddenOutput = (question, context) -> "Delivery takes 5 da\u200Bys.";
    List<String> streamed = new ArrayList<>();
    var generator = new GroundedGenerator(hiddenOutput, (q, a, c) -> true, cache, prompt, OpenTelemetry.noop());

    GenerationResult result = generator.generate(
        new GenerationRequest("How long?", null, WORKSPACE, List.of()), streamed::add);

    assertThat(result.response().answer()).isEqualTo("Delivery takes 5 days.");
    assertThat(streamed).containsExactly("Delivery takes 5 days.");
  }

  @Test
  void returnsFallbackAndSkipsCacheWhenAnswerIsUngrounded() {
    var generator = new GroundedGenerator(chat, (q, a, c) -> false, cache, prompt, OpenTelemetry.noop());
    var request = new GenerationRequest("How do I reset?", null, WORKSPACE, CHUNKS);

    GenerationResult first = generator.generate(request);
    GenerationResult second = generator.generate(request);

    assertThat(first.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(first.response().answer()).isEqualTo(GroundedGenerator.UNGROUNDED_ANSWER);
    assertThat(first.response().executionMetadata().grounding()).isEqualTo("NOT_SUPPORTED");
    assertThat(first.response().sources()).hasSize(2);
    assertThat(second.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(prompts).hasSize(2);
  }

  @Test
  void suppliesWorkspaceScopedMetadataAsIdentifiedEvidenceAndInvalidatesChangedCounts() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    var store = mock(DocumentStatisticsStore.class);
    var firstStatistics = new DocumentStatisticsStore.Statistics(100L, 70L, 20L, 4, 0, 1, 3);
    var changedStatistics = new DocumentStatisticsStore.Statistics(100L, 70L, 20L, 4, 0, 1, 5);
    var unknown = new DocumentStatisticsStore.Statistics(null, null, null);
    when(store.findAll(eq(WORKSPACE), anyCollection())).thenReturn(
        Map.of(first, firstStatistics, second, unknown),
        Map.of(first, firstStatistics, second, unknown),
        Map.of(first, changedStatistics, second, unknown));
    List<RetrievedChunk> chunks = List.of(
        new RetrievedChunk(first.toString(), "uploads/report.pdf", 0, "First page.", 0.9, 1),
        new RetrievedChunk(first.toString(), "uploads/report.pdf", 1, "Other page.", 0.8),
        new RetrievedChunk(second.toString(), "uploads/other.docx", 0, "Office text.", 0.7));
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), store);
    var request = new GenerationRequest("How many pages?", null, WORKSPACE, chunks);

    GenerationResult firstAnswer = generator.generate(request);
    GenerationResult cachedAnswer = generator.generate(request);
    GenerationResult changedAnswer = generator.generate(request);

    assertThat(firstAnswer.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(cachedAnswer.outcome()).isEqualTo(GenerationResult.Outcome.CACHED);
    assertThat(changedAnswer.outcome()).isEqualTo(GenerationResult.Outcome.ANSWERED);
    assertThat(contexts).hasSize(2);
    assertThat(contexts.getFirst()).startsWith("[1] First page.\n").contains("[2] Other page.\n", "[3] Office text.\n")
        .endsWith(GroundedGenerator.CITATION_RULE).contains("Document ID: " + first, "Filename: report.pdf",
        "Passage PDF page reported by converter: 1",
        "PDF pages reported by converter: 4; presentation slides reported by converter: 3; detected pictures: 0; detected tables: 1",
        "extracted text characters: 100; extracted text letters: 70; extracted text words: 20",
        "Document ID: " + second, "PDF pages reported by converter: unknown",
        "Citation and quotation counts are unknown", "OCR may be incomplete");
    assertThat(contexts.get(1)).contains("presentation slides reported by converter: 5");
    assertThat(firstAnswer.response().sources().getFirst().statistics().physicalPages()).isEqualTo(4);
    assertThat(firstAnswer.response().sources().getFirst().statistics().slideCount()).isEqualTo(3);
    assertThat(firstAnswer.response().sources().getLast().statistics().physicalPages()).isNull();
    assertThat(firstAnswer.response().sources().getFirst().excerpt()).isEqualTo("First page.");
    assertThat(firstAnswer.response().sources().getFirst().pageNumber()).isEqualTo(1);
    assertThat(firstAnswer.response().sources().get(1).pageNumber()).isNull();
    verify(store, times(3)).findAll(WORKSPACE, List.of(first, second));
  }

  @Test
  void neverSendsPassagesOfDocumentsOutsideTheResolvedWorkspaceToTheModel() {
    UUID document = UUID.randomUUID();
    var store = mock(DocumentStatisticsStore.class);
    when(store.findAll(eq(WORKSPACE), anyCollection())).thenReturn(Map.of());
    var generator = new GroundedGenerator(chat, (q, a, c) -> true, cache, prompt,
        OpenTelemetry.noop(), store);
    var request = new GenerationRequest("How many pages?", null, WORKSPACE,
        List.of(new RetrievedChunk(document.toString(), "private.pdf", 0, "text", 1)));

    var result = generator.generate(request);

    // The passage is left out (and counted), never sent to the model or shown as a source.
    assertThat(result.outcome()).isEqualTo(GenerationResult.Outcome.UNGROUNDED);
    assertThat(result.response().sources()).isEmpty();
    assertThat(prompts).isEmpty();
  }
}
