package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.FileWorkflowDocumentComparison;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.generation.GenerationResult;
import com.begics.rag.generation.Generator;
import com.begics.rag.model.AgentPlanner;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.store.DocumentStore;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class AgentServiceTest {
  private static final UUID WORKSPACE_ID = UUID.randomUUID();
  private final AgentPlanner planner = Mockito.mock(AgentPlanner.class);
  private final DocumentStore documents = Mockito.mock(DocumentStore.class);
  private final RagService rag = Mockito.mock(RagService.class);
  private final FileWorkflowDocumentComparison comparison =
      Mockito.mock(FileWorkflowDocumentComparison.class);
  private final AgentService service = new AgentService(planner, documents, rag, comparison);

  @Test
  void rejectsUnsupportedPlannerBeforeDocumentAccessOrProviderCalls() {
    when(planner.select("unlisted")).thenThrow(new IllegalArgumentException("not enabled"));
    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("Question?", null, null, null, null, "unlisted"), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    Mockito.verifyNoInteractions(documents, comparison);
  }

  @Test
  void dispatchesExplicitPlannerAndAnswerChoices() {
    AgentPlanner selected = Mockito.mock(AgentPlanner.class);
    when(planner.select("alternative")).thenReturn(selected);
    when(selected.modelId()).thenReturn("planner-effective");
    when(selected.plan(eq("Question?"), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("search"), null, null, null));
    when(rag.queryWithSearchQueries(any(), any(), eq(WORKSPACE_ID), any(), any(), any(), eq("answer-choice")))
        .thenReturn(new QueryExecutionResult(
            new ApiModels.QueryResponse("Selected answer", List.of(),
                new ApiModels.ExecutionMetadata("answer-effective", null, "grounding-effective", false)),
            QueryExecutionResult.Outcome.ANSWERED));
    var result = service.query(new ApiModels.AgentQueryRequest(
        "Question?", null, null, null, "answer-choice", "alternative"), WORKSPACE_ID);
    assertThat(result.answer()).isEqualTo("Selected answer");
    assertThat(result.executionMetadata()).isEqualTo(
        new ApiModels.ExecutionMetadata("answer-effective", "planner-effective", "grounding-effective", false));
    verify(rag).validateModel("answer-choice");
    verify(selected).plan(eq("Question?"), any());
    verify(selected, Mockito.times(1)).modelId();
    Mockito.verifyNoMoreInteractions(selected);
  }

  @Test
  void rejectsConfiguredTopicsBeforeListingDocumentsOrCallingThePlanner() {
    Mockito.doThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "restricted topic"))
        .when(rag).validateQuestion("restricted topic");

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("restricted topic", null, null, null), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("restricted topic");

    verify(rag).validateQuestion("restricted topic");
    Mockito.verifyNoMoreInteractions(rag);
    Mockito.verifyNoInteractions(planner, documents, comparison);
  }

  @Test
  void executesPlannerSearchPlanAndReturnsVisibleTrace() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("doc-1", "uploads/" + WORKSPACE_ID + "/manual.txt", 2, 100)));
    when(planner.plan(eq("How does setup work?"), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("setup overview", "setup prerequisites"), null, null, null));
    when(rag.queryWithSearchQueries(eq("How does setup work?"),
        eq(List.of("setup overview", "setup prerequisites")), eq(WORKSPACE_ID),
        any(DocumentStore.DocumentFilter.class), eq(null), any(), eq(null)))
        .thenReturn(new QueryExecutionResult(new ApiModels.QueryResponse("Grounded response", List.of()),
            QueryExecutionResult.Outcome.ANSWERED));

    List<String> reported = new java.util.ArrayList<>();
    var result = service.query(new ApiModels.AgentQueryRequest("How does setup work?", null, null, null),
        WORKSPACE_ID, new AnswerProgress() {
          @Override
          public void step(ApiModels.AgentStepResponse step) {
            reported.add(step.tool());
          }
        });

    assertThat(result.answer()).isEqualTo("Grounded response");
    assertThat(reported).containsExactlyElementsOf(
        result.steps().stream().map(ApiModels.AgentStepResponse::tool).toList());
    assertThat(result.steps()).extracting(ApiModels.AgentStepResponse::tool)
        .containsExactly("planner", "document-compare", "workspace-search", "workspace-search",
            "evidence-and-answer");
    assertThat(result.steps()).extracting(ApiModels.AgentStepResponse::status)
        .containsOnly("completed", "not-needed");
    verify(rag).queryWithSearchQueries(eq("How does setup work?"),
        eq(List.of("setup overview", "setup prerequisites")), eq(WORKSPACE_ID),
        any(DocumentStore.DocumentFilter.class), eq(null), any(), eq(null));
  }

  @ParameterizedTest
  @MethodSource("queryOutcomes")
  void reportsQueryOutcomesWithoutInterpretingAnswerText(
      GenerationResult.Outcome generated, String answer, String detail,
      String ragOutcome, String agentOutcome) {
    var retriever = Mockito.mock(Retriever.class);
    var generator = Mockito.mock(Generator.class);
    var exporter = InMemorySpanExporter.create();
    try (var tracerProvider = SdkTracerProvider.builder()
        .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
      var telemetry = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
      var pipeline = new RagService(retriever, generator, new RequestGuardrails(""), telemetry);
      var tracedAgent = new AgentService(planner, documents, pipeline, comparison, telemetry);
      when(planner.plan(eq("What was verified?"), any())).thenReturn(
          new AgentPlanner.AgentPlan(List.of("verification"), null, null, null));
      List<ApiModels.SourceReference> sources = generated == null ? List.of()
          : List.of(new ApiModels.SourceReference("doc-1", "manual.txt", 0, "Evidence"));
      if (generated == null) {
        when(retriever.retrieve(any())).thenReturn(new RetrievalResult(List.of(), 0));
      } else {
        when(retriever.retrieve(any())).thenReturn(new RetrievalResult(
            List.of(new RetrievedChunk("doc-1", "manual.txt", 0, "Evidence", 0.9)), 1));
        when(generator.generate(any(), any())).thenReturn(new GenerationResult(
            new ApiModels.QueryResponse(answer, sources,
                new ApiModels.ExecutionMetadata("answer-model", null, "grounding-model",
                    generated == GenerationResult.Outcome.CACHED)),
            generated));
      }

      var result = tracedAgent.query(
          new ApiModels.AgentQueryRequest("What was verified?", null, null, null), WORKSPACE_ID);

      assertThat(result.answer()).isEqualTo(answer);
      assertThat(result.sources()).isEqualTo(sources);
      assertThat(result.executionMetadata().answerCacheHit()).isEqualTo(
          generated == null ? null : generated == GenerationResult.Outcome.CACHED);
      assertThat(result.steps().getLast().detail()).contains(detail);
      var spans = exporter.getFinishedSpanItems();
      assertThat(spans).filteredOn(span -> span.getName().equals("rag.query")).singleElement()
          .satisfies(span -> {
            assertThat(span.getAttributes().get(AttributeKey.stringKey("rag.outcome"))).isEqualTo(ragOutcome);
            assertThat(span.getAttributes().get(AttributeKey.booleanKey("rag.answer.cache_hit")))
                .isEqualTo(generated == null ? null : generated == GenerationResult.Outcome.CACHED);
          });
      assertThat(spans).filteredOn(span -> span.getName().equals("agent.query")).singleElement()
          .satisfies(span -> assertThat(span.getAttributes().get(AttributeKey.stringKey("agent.outcome")))
              .isEqualTo(agentOutcome));
      if (generated == null) {
        Mockito.verifyNoInteractions(generator);
      }
    }
  }

  private static Stream<Arguments> queryOutcomes() {
    return Stream.of(
        Arguments.of(null, RagService.NO_EVIDENCE_ANSWER, "no supporting passages", "no_evidence", "no_evidence"),
        Arguments.of(GenerationResult.Outcome.UNGROUNDED, "The passages do not support an answer.",
            "grounding verification did not confirm support", "ungrounded", "ungrounded"),
        Arguments.of(GenerationResult.Outcome.ANSWERED, "I could not verify the old value; the current value is 30.",
            "answer with source references", "answered", "answered"),
        Arguments.of(GenerationResult.Outcome.CACHED, "I could not verify the old value; the current value is 30.",
            "answer with source references", "cached", "answered"));
  }

  @Test
  void answersFromSearchWhenAComparedDocumentHasNoStoredOriginal() {
    String firstSource = "leave-policy-2025.txt";
    String secondSource = "leave-policy-2026.txt";
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("first", firstSource, 1, 50),
        new DocumentStore.IndexedDocument("second", secondSource, 1, 50)));
    when(planner.plan(eq("Compare the policies"), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("policy changes"), "first", "second", "Compare versions"));
    when(rag.queryWithSearchQueries(any(), any(), eq(WORKSPACE_ID), any(), any(), any(), any()))
        .thenReturn(new QueryExecutionResult(new ApiModels.QueryResponse("Summary", List.of()),
            QueryExecutionResult.Outcome.ANSWERED));
    when(comparison.compare(any(), eq(WORKSPACE_ID)))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "S3 object not found"));

    var result = service.query(new ApiModels.AgentQueryRequest("Compare the policies", null, null, null),
        WORKSPACE_ID);

    assertThat(result.answer()).isEqualTo("Summary");
    assertThat(result.comparison()).isNull();
    assertThat(result.steps()).anySatisfy(step -> {
      assertThat(step.tool()).isEqualTo("document-compare");
      assertThat(step.status()).isEqualTo("skipped");
    });
  }

  @Test
  void stillFailsWhenTheComparisonFailsForAnotherReason() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("first", "a.txt", 1, 50),
        new DocumentStore.IndexedDocument("second", "b.txt", 1, 50)));
    when(planner.plan(any(), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("policy changes"), "first", "second", null));
    when(comparison.compare(any(), eq(WORKSPACE_ID)))
        .thenThrow(new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "too large"));

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("Compare the policies", null, null, null), WORKSPACE_ID))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
  }

  @Test
  void executesComparisonOnlyForTwoListedWorkspaceTextDocuments() {
    String firstSource = "uploads/" + WORKSPACE_ID + "/policy-v1.txt";
    String secondSource = "uploads/" + WORKSPACE_ID + "/policy-v2.pdf";
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("first", firstSource, 1, 50),
        new DocumentStore.IndexedDocument("second", secondSource, 1, 50)));
    when(planner.plan(eq("Compare the policies"), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("policy changes"), "first", "second", "Compare versions"));
    when(rag.queryWithSearchQueries(any(), any(), eq(WORKSPACE_ID), any(), any(), any(), any()))
        .thenReturn(new QueryExecutionResult(new ApiModels.QueryResponse("Summary", List.of()),
            QueryExecutionResult.Outcome.ANSWERED));
    ApiModels.DocumentCompareResponse diff = new ApiModels.DocumentCompareResponse(
        "policy-v1.txt", "policy-v2.pdf", List.of("old clause"), List.of("new clause"));
    when(comparison.compare(new ApiModels.DocumentCompareRequest(firstSource, secondSource), WORKSPACE_ID))
        .thenReturn(diff);

    var result = service.query(new ApiModels.AgentQueryRequest("Compare the policies", null, null, null),
        WORKSPACE_ID);

    assertThat(result.comparison()).isEqualTo(diff);
    assertThat(result.steps()).anySatisfy(step -> {
      assertThat(step.tool()).isEqualTo("document-compare");
      assertThat(step.status()).isEqualTo("completed");
    });
    verify(comparison).compare(new ApiModels.DocumentCompareRequest(firstSource, secondSource), WORKSPACE_ID);
  }

  @Test
  void rejectsPlansWithTooManySearchQueries() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    when(planner.plan(any(), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("one", "two", "three", "four"), null, null, null));

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("question", null, null, null), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid search plan");
  }

  @Test
  void rejectsPlaceholderPlansBeforeSearchingOrComparing() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    for (String placeholder : List.of("null", "none", "n/a", "/")) {
      when(planner.plan(any(), any())).thenReturn(
          new AgentPlanner.AgentPlan(List.of(placeholder), null, null, null));
      assertThatThrownBy(() -> service.query(
          new ApiModels.AgentQueryRequest("question", null, null, null), WORKSPACE_ID))
          .isInstanceOf(ResponseStatusException.class).hasMessageContaining("invalid search query");
    }
    verify(rag, Mockito.times(4)).validateQuestion("question");
    verify(rag, Mockito.times(4)).validateModel(null);
    Mockito.verifyNoMoreInteractions(rag);
    Mockito.verifyNoInteractions(comparison);
  }

  @Test
  void rejectsOversizedPlannerSearchQueriesBeforeRunningTools() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    when(planner.plan(any(), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("x".repeat(501)), null, null, null));

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("question", null, null, null), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid search query");

    verify(rag).validateQuestion("question");
    verify(rag).validateModel(null);
    Mockito.verifyNoMoreInteractions(rag);
    Mockito.verifyNoInteractions(comparison);
  }

  @Test
  void rejectsComparisonWhenPlannerInventsAnUnknownDocumentIdBeforeSearching() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("known", "uploads/" + WORKSPACE_ID + "/known.txt", 1, 10)));
    when(planner.plan(any(), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("question"), "known", "invented", "compare"));

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("question", null, null, null), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid workspace document IDs");

    verify(rag).validateQuestion("question");
    verify(rag).validateModel(null);
    Mockito.verifyNoMoreInteractions(rag);
    Mockito.verifyNoInteractions(comparison);
  }

  @Test
  void rejectsIncompleteComparisonIdsBeforeSearching() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("known", "uploads/" + WORKSPACE_ID + "/known.txt", 1, 10)));
    when(planner.plan(any(), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("question"), "known", null, null));

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("question", null, null, null), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid workspace document IDs");

    verify(rag).validateQuestion("question");
    verify(rag).validateModel(null);
    Mockito.verifyNoMoreInteractions(rag);
    Mockito.verifyNoInteractions(comparison);
  }

  @Test
  void rejectsComparisonIdsOutsideTheBoundedPlannerDocumentList() {
    List<DocumentStore.IndexedDocument> indexedDocuments = java.util.stream.IntStream.range(0, 101)
        .mapToObj(index -> new DocumentStore.IndexedDocument(
            "doc-" + index, "uploads/" + WORKSPACE_ID + "/document-" + index + ".txt", 1, 10))
        .toList();
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(indexedDocuments);
    when(planner.plan(eq("question"), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("question"), "doc-0", "doc-100", "compare"));

    assertThatThrownBy(() -> service.query(
        new ApiModels.AgentQueryRequest("question", null, null, null), WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid workspace document IDs");

    verify(rag).validateQuestion("question");
    verify(rag).validateModel(null);
    Mockito.verifyNoMoreInteractions(rag);
    Mockito.verifyNoInteractions(comparison);
  }
}
