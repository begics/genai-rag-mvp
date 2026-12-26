package com.begics.rag.retrieval;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.store.ChunkSearch;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.ImprovementStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridRetrieverTest {
  private static final UUID WORKSPACE = UUID.randomUUID();

  private final ChunkSearch search = Mockito.mock(ChunkSearch.class);
  private final ImprovementStore improvementStore = Mockito.mock(ImprovementStore.class);
  private final List<List<String>> embedAllCalls = new ArrayList<>();
  private final List<String> embedCalls = new ArrayList<>();
  private final EmbeddingModel embeddings = new EmbeddingModel() {
    @Override
    public float[] embed(String text) {
      embedCalls.add(text);
      return new float[] {1, 0};
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
      embedAllCalls.add(List.copyOf(texts));
      return texts.stream().map(text -> new float[] {1, 0}).toList();
    }

    @Override
    public String modelId() {
      return "test-model-v1";
    }
  };
  private final List<Integer> rerankLimits = new ArrayList<>();
  private final Reranker reranker = (query, candidates, limit) -> {
    rerankLimits.add(limit);
    return candidates.stream().limit(limit).toList();
  };

  private HybridRetriever retriever(QueryPreparation preparation) {
    when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(RetrievalConfig.defaults());
    return new HybridRetriever(search, embeddings, reranker,
        new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()),
        improvementStore, OpenTelemetry.noop(), preparation);
  }

  @Test
  void aQuestionAboutVersionsAlsoSearchesReplacedDocumentsWithinItsScope() {
    var retriever = retriever(QueryPreparation.IDENTITY);
    retriever.retrieve(new RetrievalRequest("Compare version 3 and version 4", List.of("q"), WORKSPACE, null));
    verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt(),
        eq(new DocumentStore.DocumentFilter(null, null).withReplaced()));

    var scope = new DocumentStore.DocumentFilter(null, "pdf", List.of("a.pdf"));
    retriever.retrieve(new RetrievalRequest("What did the previous policy say?", List.of("q"), WORKSPACE, scope));
    verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt(), eq(scope.withReplaced()));
  }

  @Test
  void usesUnfilteredSearchWhenNoFilterIsGiven() {
    RetrievedChunk chunk = new RetrievedChunk("doc-1", "a.txt", 0, "text", 0.9);
    when(search.search(eq(WORKSPACE), eq("q"), any(), eq("test-model-v1"), eq(20))).thenReturn(List.of(chunk));

    RetrievalResult result = retriever(QueryPreparation.IDENTITY)
        .retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null));

    assertThat(result.chunks()).containsExactly(chunk);
    assertThat(result.uniqueCandidateCount()).isEqualTo(1);
    assertThat(result.searchDurationMs()).isNotNull().isGreaterThanOrEqualTo(0);
    assertThat(result.rerankDurationMs()).isNotNull().isGreaterThanOrEqualTo(0);
    assertThat(embedCalls).containsExactly("q");
    verify(search, never()).search(any(), anyString(), any(), anyString(), anyInt(), any());
  }

  @Test
  void usesFilteredSearchWhenFilterIsSet() {
    DocumentStore.DocumentFilter filter = new DocumentStore.DocumentFilter("a.txt", null);
    when(search.search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt(), eq(filter))).thenReturn(List.of());

    RetrievalResult result = retriever(QueryPreparation.IDENTITY)
        .retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, filter));

    assertThat(result.chunks()).isEmpty();
    assertThat(result.uniqueCandidateCount()).isZero();
    verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt(), eq(filter));
    verify(search, never()).search(any(), anyString(), any(), anyString(), anyInt());
  }

  @Test
  void generatedHypotheticalTextIsEmbeddedButOriginalQuestionRemainsTheKeywordAndRerankQuery() {
    List<String> rerankQueries = new ArrayList<>();
    Reranker recordingReranker = (query, candidates, limit) -> {
      rerankQueries.add(query);
      return candidates;
    };
    QueryPreparation hypothetical = new QueryPreparation() {
      @Override
      public List<String> prepare(String question, List<String> searchQueries) {
        return searchQueries;
      }

      @Override
      public String embeddingText(String question, String searchQuery) {
        return "Hypothetical answer passage.";
      }
    };
    when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(RetrievalConfig.defaults());
    when(search.search(eq(WORKSPACE), eq("original question"), any(), eq("test-model-v1"), anyInt()))
        .thenReturn(List.of(new RetrievedChunk("doc-1", "a.txt", 0, "answer", 0.9)));
    HybridRetriever retriever = new HybridRetriever(search, embeddings, recordingReranker,
        new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()), improvementStore,
        OpenTelemetry.noop(), hypothetical);

    retriever.retrieve(new RetrievalRequest("original question", List.of("original question"), WORKSPACE, null));

    assertThat(embedCalls).containsExactly("Hypothetical answer passage.");
    assertThat(rerankQueries).containsExactly("original question");
    verify(search).search(eq(WORKSPACE), eq("original question"), any(), eq("test-model-v1"), anyInt());
  }

  @Test
  void blankFilterFallsBackToUnfilteredSearch() {
    retriever(QueryPreparation.IDENTITY).retrieve(new RetrievalRequest(
        "q", List.of("q"), WORKSPACE, new DocumentStore.DocumentFilter(" ", "")));

    verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt());
  }

  @Test
  void deduplicatesCandidatesAcrossQueriesAndEmbedsInBatch() {
    RetrievedChunk shared = new RetrievedChunk("doc-1", "a.txt", 0, "shared", 0.9);
    RetrievedChunk other = new RetrievedChunk("doc-2", "b.txt", 1, "other", 0.8);
    when(search.search(eq(WORKSPACE), eq("first"), any(), anyString(), anyInt())).thenReturn(List.of(shared));
    when(search.search(eq(WORKSPACE), eq("second"), any(), anyString(), anyInt()))
        .thenReturn(List.of(shared, other));

    RetrievalResult result = retriever(QueryPreparation.IDENTITY)
        .retrieve(new RetrievalRequest("q", List.of("first", "second"), WORKSPACE, null));

    assertThat(result.chunks()).containsExactly(shared, other);
    assertThat(result.uniqueCandidateCount()).isEqualTo(2);
    assertThat(embedAllCalls).containsExactly(List.of("first", "second"));
  }

  @Test
  void runsMultipleQueriesConcurrentlyAndKeepsQueryOrder() throws Exception {
    RetrievedChunk first = new RetrievedChunk("doc-1", "a.txt", 0, "first", 0.9);
    RetrievedChunk second = new RetrievedChunk("doc-2", "b.txt", 0, "second", 0.8);
    CountDownLatch bothStarted = new CountDownLatch(2);
    CountDownLatch fastAnswered = new CountDownLatch(1);
    // "slow" finishes only after "fast" has answered, so completion order is the reverse of query order.
    when(search.search(eq(WORKSPACE), eq("slow"), any(), anyString(), anyInt())).thenAnswer(invocation -> {
      bothStarted.countDown();
      assertThat(bothStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(fastAnswered.await(5, TimeUnit.SECONDS)).isTrue();
      return List.of(first, second);
    });
    when(search.search(eq(WORKSPACE), eq("fast"), any(), anyString(), anyInt())).thenAnswer(invocation -> {
      bothStarted.countDown();
      assertThat(bothStarted.await(5, TimeUnit.SECONDS)).isTrue();
      fastAnswered.countDown();
      return List.of(second);
    });

    RetrievalResult result = retriever(QueryPreparation.IDENTITY)
        .retrieve(new RetrievalRequest("q", List.of("slow", "fast"), WORKSPACE, null));

    assertThat(result.chunks()).containsExactly(first, second);
    assertThat(result.uniqueCandidateCount()).isEqualTo(2);
  }

  @Test
  void propagatesSearchFailureFromConcurrentQueries() {
    when(search.search(eq(WORKSPACE), eq("bad"), any(), anyString(), anyInt()))
        .thenThrow(new IllegalStateException("search down"));
    when(search.search(eq(WORKSPACE), eq("good"), any(), anyString(), anyInt())).thenReturn(List.of());

    assertThatThrownBy(() -> retriever(QueryPreparation.IDENTITY)
        .retrieve(new RetrievalRequest("q", List.of("good", "bad"), WORKSPACE, null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("search down");
  }

  @Test
  void recordsRerankAsTheSpecificFailureWithinSearch() {
    when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(RetrievalConfig.defaults());
    Reranker failedReranker = (query, candidates, limit) -> { throw new IllegalStateException("rerank failed"); };
    HybridRetriever retriever = new HybridRetriever(search, embeddings, failedReranker,
        new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()),
        improvementStore, OpenTelemetry.noop());
    try (var context = QueryDiagnosticContext.open()) {
      var failure = org.assertj.core.api.Assertions.catchThrowable(() ->
          QueryDiagnosticContext.stage("search", () ->
              retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null))));
      assertThat(failure).isInstanceOf(IllegalStateException.class);
      assertThat(context.failureStage(failure)).isEqualTo("rerank");
      assertThat(context.failureStageDurationMs(failure)).isGreaterThanOrEqualTo(0);
    }
  }

  @Test
  void concurrentSearchSpansShareTheCallerTrace() {
    InMemorySpanExporter exporter = InMemorySpanExporter.create();
    try (SdkTracerProvider provider = SdkTracerProvider.builder()
        .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
      OpenTelemetrySdk otel = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
      when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(RetrievalConfig.defaults());
      HybridRetriever retriever = new HybridRetriever(search, embeddings, reranker,
          new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()),
          improvementStore, otel, QueryPreparation.IDENTITY);
      Span parent = otel.getTracer("test").spanBuilder("rag.query").startSpan();
      try (var ignored = parent.makeCurrent()) {
        retriever.retrieve(new RetrievalRequest("q", List.of("a", "b"), WORKSPACE, null));
      } finally {
        parent.end();
      }

      List<SpanData> searches = exporter.getFinishedSpanItems().stream()
          .filter(span -> span.getName().equals("rag.retrieval")).toList();
      assertThat(searches).hasSize(2).allSatisfy(span -> {
        assertThat(span.getTraceId()).isEqualTo(parent.getSpanContext().getTraceId());
        assertThat(span.getParentSpanId()).isEqualTo(parent.getSpanContext().getSpanId());
      });
    }
  }

  @Test
  void reranksToWorkspaceResultLimit() {
    when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(new RetrievalConfig(1, 5));
    HybridRetriever retriever = new HybridRetriever(search, embeddings, reranker,
        new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()),
        improvementStore, OpenTelemetry.noop());
    when(search.search(eq(WORKSPACE), eq("q"), any(), anyString(), eq(5))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "a.txt", 0, "one", 0.9),
        new RetrievedChunk("doc-2", "b.txt", 0, "two", 0.8)));

    RetrievalResult result = retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null));

    assertThat(result.chunks()).hasSize(1);
    assertThat(result.uniqueCandidateCount()).isEqualTo(2);
    assertThat(rerankLimits).containsExactly(1);
  }

  @Test
  void aRequestedCandidatePoolWidensButNeverNarrowsOrExceedsTheMaximum() {
    HybridRetriever retriever = retriever(QueryPreparation.IDENTITY);
    when(search.search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt())).thenReturn(List.of());
    retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null, 40));
    retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null, 5));
    retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null, 500));
    var order = Mockito.inOrder(search);
    order.verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), eq(40));
    order.verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), eq(20));
    order.verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), eq(100));
  }

  private static RetrievedChunk hit(String document, int chunk) {
    return new RetrievedChunk(document, document + ".txt", chunk, document + "-" + chunk, 1.0);
  }

  @Test
  void atMostThePerDocumentCapComesFromOneDocumentUnlessFewerDocumentsExist() {
    var ranked = List.of(hit("a", 0), hit("a", 1), hit("a", 2), hit("a", 3), hit("b", 0), hit("c", 0), hit("a", 4));
    assertThat(HybridRetriever.diversify(ranked, 2, 4)).extracting(RetrievedChunk::content)
        .containsExactly("a-0", "a-1", "b-0", "c-0");
    assertThat(HybridRetriever.diversify(List.of(hit("a", 0), hit("a", 1), hit("a", 2)), 1, 3))
        .extracting(RetrievedChunk::content).containsExactly("a-0", "a-1", "a-2");
    assertThat(HybridRetriever.diversify(ranked, 0, 3)).extracting(RetrievedChunk::content)
        .containsExactly("a-0", "a-1", "a-2");
  }

  @Test
  void broadQuestionsGetTwiceThePassagesAndHitsGetTheirNeighbours() {
    when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(new RetrievalConfig(2, 20));
    List<RetrievedChunk> found = List.of(hit("00000000-0000-0000-0000-00000000000a", 1),
        hit("00000000-0000-0000-0000-00000000000a", 2), hit("00000000-0000-0000-0000-00000000000b", 5),
        hit("00000000-0000-0000-0000-00000000000c", 7), hit("00000000-0000-0000-0000-00000000000d", 9));
    when(search.search(eq(WORKSPACE), anyString(), any(), anyString(), anyInt())).thenReturn(found);
    String a = "00000000-0000-0000-0000-00000000000a";
    when(search.neighbours(eq(WORKSPACE), any(), eq(1))).thenReturn(java.util.Map.of(
        a + ":0", "a zero", a + ":1", "a one", a + ":2", "a two", a + ":3", "a three " + "x".repeat(2_000)));
    HybridRetriever retriever = new HybridRetriever(search, embeddings, reranker,
        new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()), improvementStore, OpenTelemetry.noop(),
        QueryPreparation.IDENTITY, new RetrievalOptions(1, 3, true));

    RetrievalResult broad = retriever.retrieve(new RetrievalRequest("Compare the two manuals", List.of("q"), WORKSPACE, null));
    assertThat(broad.chunks()).hasSize(4);
    RetrievalResult narrow = retriever.retrieve(new RetrievalRequest("When is maintenance?", List.of("q"), WORKSPACE, null));
    assertThat(narrow.chunks()).hasSize(2);
    // Adjacent hits do not repeat each other; the far side is capped.
    assertThat(narrow.chunks().get(0).before()).isEqualTo("a zero");
    assertThat(narrow.chunks().get(0).after()).isEmpty();
    assertThat(narrow.chunks().get(1).before()).isEmpty();
    assertThat(narrow.chunks().get(1).after()).hasSize(RetrievalOptions.NEIGHBOUR_CHARS + 1).endsWith("…");
    // Five candidates: both runs rerank all five, then keep four (broad) or two.
    assertThat(rerankLimits).containsExactly(5, 5);
  }

  @Test
  void broadQuestionsAreRecognisedInEnglishGermanAndFrench() {
    for (String broad : List.of("Summarize the report", "Give me an overview", "What are the differences?",
        "Fasse die Dokumente zusammen", "Vergleiche beide Verträge", "Gib mir einen Überblick",
        "Résumez le rapport", "Comparez les offres", "Quelles sont les différences ?")) {
      assertThat(BroadQuestions.isBroad(broad)).as(broad).isTrue();
    }
    for (String narrow : List.of("When is maintenance?", "Wer hat das unterschrieben?", "Quel est le prix ?", "")) {
      assertThat(BroadQuestions.isBroad(narrow)).as(narrow).isFalse();
    }
    assertThat(BroadQuestions.isBroad(null)).isFalse();
  }

  @Test
  void presetsSetThePassagesAndNeighboursForOneQuestionAndMentionsFilterTheSearch() {
    when(improvementStore.retrievalConfig(WORKSPACE)).thenReturn(new RetrievalConfig(5, 20));
    List<RetrievedChunk> found = new java.util.ArrayList<>();
    for (int i = 0; i < 10; i++) found.add(hit("00000000-0000-0000-0000-0000000000" + (10 + i), 1));
    when(search.search(eq(WORKSPACE), anyString(), any(), anyString(), anyInt())).thenReturn(found);
    when(search.search(eq(WORKSPACE), anyString(), any(), anyString(), anyInt(), any())).thenReturn(found);
    when(search.neighbours(eq(WORKSPACE), any(), anyInt())).thenReturn(java.util.Map.of());
    HybridRetriever retriever = new HybridRetriever(search, embeddings, reranker,
        new RagQueryCache(10, Duration.ofMinutes(1), new SimpleMeterRegistry()), improvementStore, OpenTelemetry.noop(),
        QueryPreparation.IDENTITY, new RetrievalOptions(1, 0, false));
    assertThat(retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null, null, AnswerPreset.FAST))
        .chunks()).hasSize(3);
    assertThat(retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null, null, AnswerPreset.BALANCED))
        .chunks()).hasSize(5);
    assertThat(retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, null, null, AnswerPreset.DEEP))
        .chunks()).hasSize(8);
    verify(search).neighbours(eq(WORKSPACE), any(), eq(2));
    verify(search).neighbours(eq(WORKSPACE), any(), eq(1));
    verify(search, never()).neighbours(eq(WORKSPACE), any(), eq(0));

    var mentions = new DocumentStore.DocumentFilter(null, null, List.of("a.txt", "b.txt"));
    retriever.retrieve(new RetrievalRequest("q", List.of("q"), WORKSPACE, mentions));
    verify(search).search(eq(WORKSPACE), eq("q"), any(), anyString(), anyInt(), eq(mentions));
    assertThat(AnswerPreset.parse(null)).isEqualTo(AnswerPreset.BALANCED);
    assertThat(AnswerPreset.parse(" Deep ")).isEqualTo(AnswerPreset.DEEP);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> AnswerPreset.parse("turbo"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void optionsAreBounded() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RetrievalOptions(3, 0, false))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RetrievalOptions(0, -1, false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void appliesQueryPreparationBeforeSearch() {
    QueryPreparation rewrite = (question, queries) -> List.of(question + " rewritten");

    retriever(rewrite).retrieve(new RetrievalRequest("q", List.of("ignored"), WORKSPACE, null));

    verify(search).search(eq(WORKSPACE), eq("q rewritten"), any(), anyString(), anyInt());
    verify(search, never()).search(eq(WORKSPACE), eq("ignored"), any(), anyString(), anyInt());
  }
}
