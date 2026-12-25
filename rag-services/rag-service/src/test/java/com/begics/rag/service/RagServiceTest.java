package com.begics.rag.service;

import com.begics.rag.testsupport.RagServices;
import com.begics.rag.cache.RagQueryCache;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.generation.GenerationResult;
import com.begics.rag.generation.GenerationRequest;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.observability.QueryDiagnosticContext;
import io.opentelemetry.api.OpenTelemetry;
import com.begics.rag.generation.ChatModel;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.store.DocumentStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagServiceTest {
  private static final UUID WORKSPACE = UUID.fromString("3f1d2c4b-5a69-4e70-8b91-a2b3c4d5e6f7");
  private final DocumentStore store = Mockito.mock(DocumentStore.class);
  private final EmbeddingModel embeddings = new EmbeddingModel() {
    @Override
    public float[] embed(String text) {
      return new float[] {1, 0};
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
      return texts.stream().map(text -> new float[] {1, 0}).toList();
    }

    @Override
    public String modelId() {
      return "test-model-v1";
    }
  };
  private final ChatModel chat = (question, context) -> "answer";
  private final Reranker reranker = (query, candidates, limit) -> candidates.stream().limit(limit).toList();
  private final RagService service = RagServices.of(store, embeddings, chat, reranker);

  @Test
  void queryContractsDoNotExposeRequestScopedModelSelection() {
    var queryFields = java.util.Arrays.stream(ApiModels.QueryRequest.class.getRecordComponents())
        .map(java.lang.reflect.RecordComponent::getName).toList();
    var agentFields = java.util.Arrays.stream(ApiModels.AgentQueryRequest.class.getRecordComponents())
        .map(java.lang.reflect.RecordComponent::getName).toList();

    assertThat(queryFields).doesNotContain("chatModel", "plannerModel");
    assertThat(agentFields).doesNotContain("chatModel", "plannerModel");
  }

  @Test
  void recordsSearchAndRerankStageTimersOnlyWhenRetrievalReportsThem() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    RetrievedChunk chunk = new RetrievedChunk("doc", "a.txt", 0, "evidence", 1.0);
    AtomicInteger calls = new AtomicInteger();
    RagService service = RagServices.of(
        request -> calls.getAndIncrement() == 0
            ? new RetrievalResult(List.of(chunk), 1, 30L, 12L) : new RetrievalResult(List.of(chunk), 1),
        (request, onDraft) -> new GenerationResult(
            new ApiModels.QueryResponse("unverified", List.of()), GenerationResult.Outcome.UNGROUNDED),
        new RequestGuardrails(""), OpenTelemetry.noop(), meters);

    service.query(new ApiModels.QueryRequest("first question"), UUID.randomUUID());
    service.query(new ApiModels.QueryRequest("second question"), UUID.randomUUID());

    var search = meters.get("rag.query.stage.duration").tag("stage", "search").timer();
    assertThat(search.count()).isEqualTo(1);
    assertThat(search.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS)).isEqualTo(30);
    assertThat(meters.get("rag.query.stage.duration").tag("stage", "rerank").timer().count()).isEqualTo(1);
  }

  private static com.begics.rag.retrieval.RetrievalCorrection correction(
      com.begics.rag.retrieval.RetrievalAssessment.Verdict verdict, List<String> rewritten) {
    return new com.begics.rag.retrieval.RetrievalCorrection(verdict,
        com.begics.rag.retrieval.RetrievalAssessment.Verdict.INCORRECT, !rewritten.isEmpty(), rewritten,
        "the 1988 convention city", 0.02, 0.004);
  }

  @Test
  void theEvidenceCheckTravelsWithAnAnswerAndANoEvidenceAbstention() {
    RetrievedChunk chunk = new RetrievedChunk("doc", "a.txt", 0, "evidence", 1.0);
    AtomicInteger calls = new AtomicInteger();
    RagService service = new RagService(
        request -> calls.getAndIncrement() == 0
            ? new RetrievalResult(List.of(chunk), 1, null, null,
                correction(com.begics.rag.retrieval.RetrievalAssessment.Verdict.CORRECT, List.of("launch schedule")))
            : new RetrievalResult(List.of(), 1, null, null,
                correction(com.begics.rag.retrieval.RetrievalAssessment.Verdict.INCORRECT, List.of("convention 1988"))),
        (request, onDraft) -> new GenerationResult(new ApiModels.QueryResponse("April [1]", List.of(),
            new ApiModels.ExecutionMetadata("answer", null, "ground", false, null, null, "SUPPORTED")),
            GenerationResult.Outcome.ANSWERED),
        new RequestGuardrails(""), OpenTelemetry.noop(), new SimpleMeterRegistry(),
        query -> { throw new AssertionError("no suggestions without import rights"); });

    var answered = service.execute(QueryCommand.direct(new ApiModels.QueryRequest("When?"), WORKSPACE,
        AnswerProgress.NONE)).response();
    assertThat(answered.executionMetadata().grounding()).isEqualTo("SUPPORTED");
    assertThat(answered.executionMetadata().retrieval().verdict()).isEqualTo("CORRECT");
    assertThat(answered.executionMetadata().retrieval().firstVerdict()).isEqualTo("INCORRECT");
    assertThat(answered.executionMetadata().retrieval().searchedAgain()).isTrue();
    assertThat(answered.executionMetadata().retrieval().rewrittenQueries()).containsExactly("launch schedule");
    assertThat(answered.executionMetadata().retrieval().topScore()).isEqualTo(0.02);
    assertThat(answered.executionMetadata().retrieval().firstTopScore()).isEqualTo(0.004);

    var abstained = service.execute(QueryCommand.direct(new ApiModels.QueryRequest("Which city?"), WORKSPACE,
        AnswerProgress.NONE)).response();
    assertThat(abstained.answer()).isEqualTo(RagService.NO_EVIDENCE_ANSWER);
    assertThat(abstained.executionMetadata().retrieval().verdict()).isEqualTo("INCORRECT");
    assertThat(abstained.executionMetadata().retrieval().missing()).isEqualTo("the 1988 convention city");
    assertThat(abstained.executionMetadata().retrieval().suggestions()).isEmpty();
  }

  @Test
  void papersAreSuggestedOnlyForUncoveredQuestionsOfAccountsThatMayImportAndOnlyFromTheRewrittenSearch() {
    List<String> suggestedFor = new java.util.ArrayList<>();
    var paper = new ApiModels.PaperSuggestion("1706.03762", "Attention Is All You Need", List.of("A. Vaswani"), 2017);
    AtomicInteger calls = new AtomicInteger();
    RagService service = new RagService(
        request -> switch (calls.getAndIncrement()) {
          case 0, 1 -> new RetrievalResult(List.of(), 1, null, null,
              correction(com.begics.rag.retrieval.RetrievalAssessment.Verdict.INCORRECT, List.of("attention transformer")));
          default -> new RetrievalResult(List.of(), 1, null, null,
              correction(com.begics.rag.retrieval.RetrievalAssessment.Verdict.INCORRECT, List.of()));
        },
        (request, onDraft) -> { throw new AssertionError("must not generate"); },
        new RequestGuardrails(""), OpenTelemetry.noop(), new SimpleMeterRegistry(),
        query -> { suggestedFor.add(query); return List.of(paper); });
    var request = new ApiModels.QueryRequest("Who wrote the transformer paper?");

    var importer = service.execute(QueryCommand.direct(request, WORKSPACE, AnswerProgress.NONE, true)).response();
    assertThat(importer.executionMetadata().retrieval().suggestions()).containsExactly(paper);
    assertThat(suggestedFor).containsExactly("attention transformer");

    var reader = service.execute(QueryCommand.direct(request, WORKSPACE, AnswerProgress.NONE, false)).response();
    assertThat(reader.executionMetadata().retrieval().suggestions()).isEmpty();

    var notRewritten = service.execute(QueryCommand.direct(request, WORKSPACE, AnswerProgress.NONE, true)).response();
    assertThat(notRewritten.executionMetadata().retrieval().suggestions()).isEmpty();
    assertThat(suggestedFor).hasSize(1);
  }

  @Test
  void withoutAnEvidenceCheckTheResponseIsUnchanged() {
    RagService service = RagServices.of(request -> new RetrievalResult(List.of(), 1),
        (request, onDraft) -> { throw new AssertionError("must not generate"); },
        new RequestGuardrails(""), OpenTelemetry.noop(), new SimpleMeterRegistry());
    assertThat(service.query(new ApiModels.QueryRequest("q"), WORKSPACE).executionMetadata()).isNull();
  }

  @Test
  void countsCompletedQueriesByOutcome() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    RetrievedChunk chunk = new RetrievedChunk("doc", "a.txt", 0, "evidence", 1.0);
    AtomicInteger retrievals = new AtomicInteger();
    RagService counted = RagServices.of(
        request -> new RetrievalResult(retrievals.getAndIncrement() == 0 ? List.of() : List.of(chunk), 1),
        (request, onDraft) -> new GenerationResult(
            new ApiModels.QueryResponse("unverified", List.of()), GenerationResult.Outcome.UNGROUNDED),
        new RequestGuardrails(""), OpenTelemetry.noop(), meters);

    counted.query(new ApiModels.QueryRequest("first question"), UUID.randomUUID());
    counted.query(new ApiModels.QueryRequest("second question"), UUID.randomUUID());

    assertThat(meters.get("rag.query.outcomes").tag("outcome", "no_evidence").counter().count()).isEqualTo(1);
    assertThat(meters.get("rag.query.outcomes").tag("outcome", "ungrounded").counter().count()).isEqualTo(1);
    assertThat(meters.get("rag.query.outcomes").tag("outcome", "answered").counter().count()).isZero();
    assertThat(meters.get("rag.query.outcomes").tag("outcome", "cached").counter().count()).isZero();
    assertThat(meters.get("rag.query.duration").tag("outcome", "no_evidence").timer().count()).isEqualTo(1);
    assertThat(meters.get("rag.query.duration").tag("outcome", "ungrounded").timer().count()).isEqualTo(1);
    assertThat(meters.get("rag.retrieval.returned.chunks").summary().count()).isEqualTo(2);
    assertThat(meters.get("rag.retrieval.returned.chunks").summary().totalAmount()).isEqualTo(1);
    assertThat(meters.get("rag.query.errors").counter().count()).isZero();
  }

  @Test
  void recordsQueryErrorsWithoutCallingThemAnswerQualityFailures() {
    var meters = new SimpleMeterRegistry();
    var counted = RagServices.of(request -> { throw new IllegalStateException("retrieval failed"); },
        (request, onDraft) -> { throw new AssertionError("must not generate"); },
        new RequestGuardrails(""), OpenTelemetry.noop(), meters);
    try (var context = QueryDiagnosticContext.open()) {
      var failure = org.assertj.core.api.Assertions.catchThrowable(() ->
          counted.query(new ApiModels.QueryRequest("question"), WORKSPACE));
      assertThat(failure).isInstanceOf(IllegalStateException.class);
      assertThat(context.failureStage(failure)).isEqualTo("search");
      assertThat(context.failureStageDurationMs(failure)).isGreaterThanOrEqualTo(0);
    }
    assertThat(meters.get("rag.query.errors").counter().count()).isEqualTo(1);
    assertThat(meters.get("rag.query.duration").tag("outcome", "error").timer().count()).isEqualTo(1);
  }

  @Test
  void queriesRetrievedContentAndReferences() {
    String objectKey = "uploads/workspace-id/private-id/source.txt";
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", objectKey, 3, "retrieved text", 0.9)));
    ApiModels.QueryResponse response = service.query(new ApiModels.QueryRequest("question"), WORKSPACE);
    assertThat(response.answer()).isEqualTo("answer");
    assertThat(response.sources()).containsExactly(
        new ApiModels.SourceReference("doc-1", "source.txt", 3, "retrieved text"));
    verify(store).search(eq(WORKSPACE),
        eq("question"), any(), eq("test-model-v1"), eq(20));
  }

  @Test
  void passesSelectedPromptVersionToGeneration() {
    var generatedRequest = new AtomicReference<GenerationRequest>();
    RetrievedChunk chunk = new RetrievedChunk("doc", "source.txt", 0, "evidence", 1.0);
    RagService selectedPromptService = RagServices.of(
        request -> new RetrievalResult(List.of(chunk), 1, 123L, 45L),
        (request, onDraft) -> {
          generatedRequest.set(request);
          return new GenerationResult(new ApiModels.QueryResponse("answer", List.of()),
              GenerationResult.Outcome.ANSWERED);
        },
        new RequestGuardrails(""), OpenTelemetry.noop(), new SimpleMeterRegistry());

    selectedPromptService.query(new ApiModels.QueryRequest("question", null, null, null, "v2"), WORKSPACE);

    assertThat(generatedRequest.get().promptVersion()).isEqualTo("v2");
    assertThat(generatedRequest.get().workspaceId()).isEqualTo(WORKSPACE);
    assertThat(generatedRequest.get().searchDurationMs()).isEqualTo(123);
    assertThat(generatedRequest.get().rerankDurationMs()).isEqualTo(45);
  }

  @Test
  void rejectsAConfiguredTopicBeforeEmbeddingOrSearching() {
    RequestGuardrails guardrails = new RequestGuardrails("synthetic blocked marker");
    RagService guarded = RagServices.of(store, embeddings, chat, reranker,
        guardrails, (question, answer, context) -> true);

    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> guarded.query(new ApiModels.QueryRequest("Synthetic blocked marker"), WORKSPACE))
        .isInstanceOf(ResponseStatusException.class);

    Mockito.verifyNoInteractions(store);
  }

  @Test
  void abstainsWhenGroundingVerificationDoesNotConfirmSupport() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "source passage", 0.9)));
    AtomicInteger chatCalls = new AtomicInteger();
    AtomicInteger groundingCalls = new AtomicInteger();
    RagService guarded = RagServices.of(store, embeddings,
        (question, context) -> {
          chatCalls.incrementAndGet();
          return "unverified answer";
        }, reranker,
        new RequestGuardrails(""),
        (question, answer, context) -> {
          groundingCalls.incrementAndGet();
          return false;
        });

    ApiModels.QueryResponse response = guarded.query(new ApiModels.QueryRequest("question"), WORKSPACE);
    guarded.query(new ApiModels.QueryRequest("question"), WORKSPACE);

    assertThat(response.answer()).contains("could not verify");
    assertThat(response.sources()).hasSize(1);
    assertThat(chatCalls).hasValue(2);
    assertThat(groundingCalls).hasValue(2);
  }

  @Test
  void cachesOnlyGroundedAnswersAndScopesThemToWorkspaceAndRetrievedEvidence() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    RetrievedChunk firstEvidence = new RetrievedChunk("doc-1", "source.txt", 0, "same evidence", 0.9);
    RetrievedChunk otherWorkspaceEvidence =
        new RetrievedChunk("doc-2", "source.txt", 0, "same evidence", 0.9);
    RetrievedChunk changedEvidence = new RetrievedChunk("doc-1", "source.txt", 0, "changed evidence", 0.9);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of(firstEvidence), List.of(firstEvidence), List.of(otherWorkspaceEvidence),
            List.of(changedEvidence), List.of(firstEvidence));
    AtomicInteger embeddingCalls = new AtomicInteger();
    EmbeddingModel countingEmbeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        embeddingCalls.incrementAndGet();
        return new float[] {1, 0};
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        return texts.stream().map(text -> new float[] {1, 0}).toList();
      }

      @Override
      public String modelId() {
        return "test-model-v1";
      }
    };
    AtomicInteger chatCalls = new AtomicInteger();
    AtomicInteger groundingCalls = new AtomicInteger();
    RagService cachingService = RagServices.of(store, countingEmbeddings,
        (question, context) -> "answer-" + chatCalls.incrementAndGet(), reranker,
        new RequestGuardrails(""),
        (question, answer, context) -> {
          groundingCalls.incrementAndGet();
          return true;
        }, new RagQueryCache(10, Duration.ofMinutes(5), new SimpleMeterRegistry()));

    ApiModels.QueryResponse first = cachingService.query(
        new ApiModels.QueryRequest("question"), firstWorkspace);
    ApiModels.QueryResponse repeated = cachingService.query(
        new ApiModels.QueryRequest("question"), firstWorkspace);
    ApiModels.QueryResponse otherWorkspace = cachingService.query(
        new ApiModels.QueryRequest("question"), secondWorkspace);
    ApiModels.QueryResponse updatedEvidence = cachingService.query(
        new ApiModels.QueryRequest("question"), firstWorkspace);
    ApiModels.QueryResponse differentProfile = cachingService.query(
        new ApiModels.QueryRequest("question", null, null, "summary"), firstWorkspace);

    assertThat(first.answer()).isEqualTo("answer-1");
    assertThat(repeated.answer()).isEqualTo("answer-1");
    assertThat(otherWorkspace.answer()).isEqualTo("answer-2");
    assertThat(updatedEvidence.answer()).isEqualTo("answer-3");
    assertThat(differentProfile.answer()).isEqualTo("answer-4");
    assertThat(embeddingCalls).hasValue(1);
    assertThat(chatCalls).hasValue(4);
    assertThat(groundingCalls).hasValue(4);
    assertThat(updatedEvidence.sources().getFirst().excerpt()).isEqualTo("changed evidence");
  }

  @Test
  void runsPlannedSearchQueriesThenDeduplicatesCandidatesBeforeReranking() {
    RetrievedChunk shared = new RetrievedChunk("doc-1", "source.txt", 0, "shared passage", 0.9);
    RetrievedChunk focused = new RetrievedChunk("doc-2", "manual.txt", 1, "focused passage", 0.8);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenAnswer(invocation -> invocation.getArgument(1).equals("setup overview")
            ? List.of(shared) : List.of(shared, focused));
    List<RetrievedChunk> rerankedCandidates = new java.util.ArrayList<>();
    RagService multiQueryService = RagServices.of(store, embeddings,
        (question, context) -> context, (query, candidates, limit) -> {
          rerankedCandidates.addAll(candidates);
          return candidates;
        });

    QueryExecutionResult result = multiQueryService.execute(new QueryCommand(
        "How do I set it up?", List.of("setup overview", "setup prerequisites"),
        WORKSPACE, null, null, AnswerProgress.NONE, null));

    assertThat(result.outcome()).isEqualTo(QueryExecutionResult.Outcome.ANSWERED);
    assertThat(result.response().answer()).contains("shared passage", "focused passage");
    assertThat(rerankedCandidates).containsExactly(shared, focused);
    verify(store).search(eq(WORKSPACE), eq("setup overview"),
        any(), eq("test-model-v1"), eq(20));
    verify(store).search(eq(WORKSPACE), eq("setup prerequisites"),
        any(), eq("test-model-v1"), eq(20));
  }

  @Test
  void batchesUncachedMultiQueryEmbeddingsIntoASingleEmbedAllCall() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of());
    AtomicInteger embedAllCalls = new AtomicInteger();
    List<List<String>> batchedInputs = new java.util.ArrayList<>();
    EmbeddingModel batchingEmbeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        throw new AssertionError("Expected batched embedAll for multiple uncached queries");
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        embedAllCalls.incrementAndGet();
        batchedInputs.add(List.copyOf(texts));
        return texts.stream().map(text -> new float[] {1, 0}).toList();
      }

      @Override
      public String modelId() {
        return "test-model-v1";
      }
    };
    RagService batchingService = RagServices.of(store, batchingEmbeddings,
        (question, context) -> "answer", reranker);

    batchingService.execute(new QueryCommand(
        "How do I configure it?", List.of("q1", "q2", "q3"),
        WORKSPACE, null, null, AnswerProgress.NONE, null));

    assertThat(embedAllCalls).hasValue(1);
    assertThat(batchedInputs).containsExactly(List.of("q1", "q2", "q3"));
  }

  @Test
  void forwardsSourceAndDocumentTypeFiltersToRetrieval() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class),
        org.mockito.ArgumentMatchers.any(DocumentStore.DocumentFilter.class))).thenReturn(List.of());
    DocumentStore.DocumentFilter filter = new DocumentStore.DocumentFilter("manual.pdf", "pdf");

    service.execute(new QueryCommand("question", List.of("question"), WORKSPACE,
        filter, null, AnswerProgress.NONE, null));

    verify(store).search(eq(WORKSPACE), eq("question"), any(),
        eq("test-model-v1"), eq(20), eq(filter));
  }

  @Test
  void appliesASelectedAssistantProfileOnlyToTheAnswerPrompt() {
    RetrievedChunk chunk = new RetrievedChunk("doc-1", "source.txt", 0, "source evidence", 0.9);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of(chunk));
    List<String> suppliedQuestions = new java.util.ArrayList<>();
    RagService profiledService = RagServices.of(store, embeddings,
        (question, context) -> {
          suppliedQuestions.add(question);
          return "answer";
        }, reranker);

    profiledService.query(new ApiModels.QueryRequest("How do I fix it?", null, null, "support"),
        WORKSPACE);

    assertThat(suppliedQuestions).containsExactly(
        "Answer as a product support assistant. Give concise troubleshooting steps and state "
            + "when the indexed sources do not establish a solution. Question: How do I fix it?");
    verify(store).search(eq(WORKSPACE), eq("How do I fix it?"),
        any(), eq("test-model-v1"), eq(20));
  }

  @Test
  void rejectsUnknownAssistantProfiles() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
        service.query(new ApiModels.QueryRequest("question", null, null, "unrestricted"),
            WORKSPACE))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
        .hasMessageContaining("Unsupported assistant mode");
  }

  @Test
  void sendsRetrievedCandidatesToTheRerankerBeforeBuildingAnswerContext() {
    RetrievedChunk lessRelevant = new RetrievedChunk("doc-1", "source.txt", 0, "less relevant", 0.9);
    RetrievedChunk moreRelevant = new RetrievedChunk("doc-2", "other.txt", 1, "more relevant", 0.7);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of(lessRelevant, moreRelevant));
    List<RetrievedChunk> reranked = new java.util.ArrayList<>();
    Reranker orderingReranker = (query, candidates, limit) -> {
      reranked.addAll(candidates);
      return List.of(moreRelevant);
    };
    List<String> suppliedContext = new java.util.ArrayList<>();
    RagService rerankedService = RagServices.of(store, embeddings,
        (question, context) -> {
          suppliedContext.add(context);
          return "answer";
        }, orderingReranker);

    ApiModels.QueryResponse response = rerankedService.query(new ApiModels.QueryRequest("question"), WORKSPACE);

    assertThat(reranked).containsExactly(lessRelevant, moreRelevant);
    assertThat(suppliedContext).containsExactly(
        "[1] more relevant\n" + com.begics.rag.generation.GroundedGenerator.CITATION_RULE);
    assertThat(response.sources())
        .containsExactly(new ApiModels.SourceReference("doc-2", "other.txt", 1, "more relevant"));
  }

  @Test
  void abstainsWithoutCallingTheChatModelWhenRetrievalIsEmpty() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of());
    RagService noMatchService = RagServices.of(store, embeddings,
        (question, context) -> { throw new AssertionError("chat model must not be called"); },
        reranker);
    ApiModels.QueryResponse response = noMatchService.query(new ApiModels.QueryRequest("question"), WORKSPACE);
    assertThat(response.answer()).contains("could not find an answer");
    assertThat(response.sources()).isEmpty();
  }

  @Test
  void reportsStoreFailureRatherThanFabricatingSuccess() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenThrow(new IllegalStateException("database unavailable"));
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.query(new ApiModels.QueryRequest("question"), WORKSPACE))
        .isInstanceOf(IllegalStateException.class).hasMessage("database unavailable");
  }

  @Test
  void reportsProviderFailureRatherThanFabricatingSuccess() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "retrieved text", 0.9)));
    AtomicInteger chatCalls = new AtomicInteger();
    RagService failingProviderService = RagServices.of(store, embeddings,
        (question, context) -> {
          chatCalls.incrementAndGet();
          throw new IllegalStateException("provider unavailable");
        },
        reranker);
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> failingProviderService.query(new ApiModels.QueryRequest("question"), WORKSPACE))
        .isInstanceOf(IllegalStateException.class).hasMessage("provider unavailable");
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> failingProviderService.query(new ApiModels.QueryRequest("question"), WORKSPACE))
        .isInstanceOf(IllegalStateException.class).hasMessage("provider unavailable");
    assertThat(chatCalls).hasValue(2);
  }

  @Test
  void reportsRerankerFailureWithoutCallingTheAnswerModel() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "retrieved text", 0.9)));
    Reranker failingReranker = (question, candidates, limit) -> {
      throw new IllegalStateException("reranker unavailable");
    };
    RagService failingService =
        RagServices.of(store, embeddings, chat, failingReranker);

    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> failingService.query(new ApiModels.QueryRequest("question"), WORKSPACE))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("reranker unavailable");
  }

  @Test
  void reportsGroundingVerifierFailureAndDoesNotCacheTheUnverifiedAnswer() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "retrieved text", 0.9)));
    AtomicInteger answerCalls = new AtomicInteger();
    AtomicInteger verificationCalls = new AtomicInteger();
    RagService failingService = RagServices.of(store, embeddings,
        (question, context) -> "answer-" + answerCalls.incrementAndGet(), reranker,
        new RequestGuardrails(""),
        (question, answer, context) -> {
          verificationCalls.incrementAndGet();
          throw new IllegalStateException("grounding verifier unavailable");
        });

    for (int attempt = 0; attempt < 2; attempt++) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
          () -> failingService.query(new ApiModels.QueryRequest("question"), WORKSPACE))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("grounding verifier unavailable");
    }

    assertThat(answerCalls).hasValue(2);
    assertThat(verificationCalls).hasValue(2);
  }
}
