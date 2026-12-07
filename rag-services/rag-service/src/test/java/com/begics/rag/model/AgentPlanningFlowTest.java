package com.begics.rag.model;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.FileWorkflowDocumentComparison;
import com.begics.rag.api.AgentController;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.generation.GenerationRequest;
import com.begics.rag.generation.GenerationResult;
import com.begics.rag.generation.Generator;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.service.AgentService;
import com.begics.rag.service.RagService;
import com.begics.rag.service.RequestGuardrails;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.store.DocumentStore;
import io.opentelemetry.api.OpenTelemetry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class AgentPlanningFlowTest {
  private static final UUID WORKSPACE_ID =
      UUID.fromString("ff24fa12-e7d3-4e98-8f40-9c6e7c090cd1");
  private static final String WORKSPACE_HEADER = WORKSPACE_ID.toString();
  private static final String SOURCE = "uploads/" + WORKSPACE_HEADER + "/manual.md";

  private final StructuredChatModel plannerChat = Mockito.mock(StructuredChatModel.class);
  private final DocumentStore documents = Mockito.mock(DocumentStore.class);
  private static final List<RetrievedChunk> EVIDENCE =
      List.of(new RetrievedChunk("manual-1", SOURCE, 1, "Install the package.", 0.9));

  private final Retriever retriever = Mockito.mock(Retriever.class);
  private final Generator generator = Mockito.mock(Generator.class);
  private final FileWorkflowDocumentComparison comparison =
      Mockito.mock(FileWorkflowDocumentComparison.class);
  private final WorkspaceAccessService workspaces = Mockito.mock(WorkspaceAccessService.class);
  private final AgentPlanner planner =
      new StructuredAgentPlanner(plannerChat, JsonMapper.builder().build());
  private final AgentService agent = new AgentService(planner, documents,
      new RagService(retriever, generator, new RequestGuardrails(""), OpenTelemetry.noop()), comparison);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AgentController(agent, workspaces,
      tools.jackson.databind.json.JsonMapper.builder().build(),
      new com.begics.rag.service.OpsQueryRecorder(Mockito.mock(com.begics.rag.store.OpsMetricsStore.class))))
      .setControllerAdvice(new ValidationAdvice())
      .build();

  @BeforeEach
  void setUpWorkspace() {
    when(workspaces.resolve(any(), eq(WORKSPACE_HEADER))).thenReturn(WORKSPACE_ID);
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("manual-1", SOURCE, 2, 128)));
  }

  private void stubAnswer(String answer) {
    when(retriever.retrieve(any())).thenReturn(new RetrievalResult(EVIDENCE, EVIDENCE.size()));
    when(generator.generate(any(), any())).thenReturn(new GenerationResult(
        new ApiModels.QueryResponse(answer,
            List.of(new ApiModels.SourceReference("manual-1", "manual.md", 1, "Install the package."))),
        GenerationResult.Outcome.ANSWERED));
  }

  @Test
  void recordsSuccessfulPlannerCallInTheCurrentQueryContext() {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["setup overview"],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));
    stubAnswer("Install the package first.");
    AgentPlanner configuredPlanner = new AgentPlanner() {
      @Override
      public String modelId() {
        return "planner-test";
      }

      @Override
      public AgentPlan plan(String question, List<AgentDocument> documents) {
        return planner.plan(question, documents);
      }
    };
    var service = new AgentService(configuredPlanner, documents,
        new RagService(retriever, generator, new RequestGuardrails(""), OpenTelemetry.noop()), comparison);
    try (var ignored = QueryDiagnosticContext.open()) {
      service.query(new ApiModels.AgentQueryRequest("How do I set this up?", null, null, null), WORKSPACE_ID);
      org.assertj.core.api.Assertions.assertThat(QueryDiagnosticContext.currentPlannerDurationMs())
          .isNotNull().isGreaterThanOrEqualTo(0);
      org.assertj.core.api.Assertions.assertThat(QueryDiagnosticContext.currentPlannerModelId()).isEqualTo("planner-test");
    }
    org.assertj.core.api.Assertions.assertThat(QueryDiagnosticContext.currentPlannerDurationMs()).isNull();
  }

  @Test
  void plansSearchesAndReturnsAnswerSourcesAndVisibleToolTrace() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["setup overview","setup prerequisites"],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));
    stubAnswer("Install the package first.");

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"How do I set this up?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("Install the package first."))
        .andExpect(jsonPath("$.sources[0].documentId").value("manual-1"))
        .andExpect(jsonPath("$.steps[0].tool").value("planner"))
        .andExpect(jsonPath("$.steps[1].tool").value("document-compare"))
        .andExpect(jsonPath("$.steps[1].status").value("not-needed"))
        .andExpect(jsonPath("$.steps[2].tool").value("workspace-search"))
        .andExpect(jsonPath("$.steps[3].tool").value("workspace-search"))
        .andExpect(jsonPath("$.steps[4].tool").value("evidence-and-answer"))
        .andExpect(jsonPath("$.maxSteps").value(6))
        .andExpect(jsonPath("$.outcome").doesNotHaveJsonPath());

    verify(plannerChat).answerWithSchema(anyString(),
        org.mockito.ArgumentMatchers.argThat(input ->
            input.contains("\"question\":\"How do I set this up?\"")
                && input.contains("\"id\":\"manual-1\"")
                && input.contains("manual.md")),
        anyString());
    verify(retriever).retrieve(new RetrievalRequest("How do I set this up?",
        List.of("setup overview", "setup prerequisites"), WORKSPACE_ID,
        new DocumentStore.DocumentFilter(null, null)));
  }

  @Test
  void sendsQuestionFiltersAndAnswerModeThroughTheAgentFlow() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["retention policy"],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));
    stubAnswer("The policy says 30 days.");

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"question":"How long is data retained?","source":"manual.md",
                 "documentType":"policy","assistantMode":"support"}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("The policy says 30 days."));

    verify(retriever).retrieve(new RetrievalRequest("How long is data retained?", List.of("retention policy"),
        WORKSPACE_ID, new DocumentStore.DocumentFilter("manual.md", "policy")));
    verify(generator).generate(eq(new GenerationRequest("How long is data retained?", "support", WORKSPACE_ID,
        EVIDENCE)), any());
  }

  @Test
  void comparesOnlyTheTwoWorkspaceDocumentsSelectedByThePlanner() throws Exception {
    String firstSource = "uploads/" + WORKSPACE_HEADER + "/policy-2025.txt";
    String secondSource = "uploads/" + WORKSPACE_HEADER + "/policy-2026.pdf";
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("policy-2025", firstSource, 1, 50),
        new DocumentStore.IndexedDocument("policy-2026", secondSource, 1, 50)));
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["policy changes"],
            "firstDocumentId":"policy-2025","secondDocumentId":"policy-2026",
            "comparisonRationale":"The request asks to compare both versions"
            """));
    when(comparison.compare(new ApiModels.DocumentCompareRequest(firstSource, secondSource), WORKSPACE_ID))
        .thenReturn(new ApiModels.DocumentCompareResponse(
            "policy-2025.txt", "policy-2026.pdf", List.of("Old limit"), List.of("New limit")));
    stubAnswer("The limit changed.");

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Compare these policies\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.comparison.firstFilename").value("policy-2025.txt"))
        .andExpect(jsonPath("$.comparison.removedParagraphs[0]").value("Old limit"))
        .andExpect(jsonPath("$.comparison.addedParagraphs[0]").value("New limit"))
        .andExpect(jsonPath("$.steps[1].status").value("completed"));

    verify(comparison).compare(new ApiModels.DocumentCompareRequest(firstSource, secondSource), WORKSPACE_ID);
  }

  @Test
  void runsMaximumPlanOnlyOnceWithoutReplanningOrRepeatingTools() throws Exception {
    String firstSource = "uploads/" + WORKSPACE_HEADER + "/first.txt";
    String secondSource = "uploads/" + WORKSPACE_HEADER + "/second.txt";
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("first", firstSource, 1, 50),
        new DocumentStore.IndexedDocument("second", secondSource, 1, 50)));
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["first policy","second policy","policy differences"],
            "firstDocumentId":"first","secondDocumentId":"second",
            "comparisonRationale":"Compare the two documents"
            """));
    var compareRequest = new ApiModels.DocumentCompareRequest(firstSource, secondSource);
    when(comparison.compare(compareRequest, WORKSPACE_ID))
        .thenReturn(new ApiModels.DocumentCompareResponse("first.txt", "second.txt", List.of(), List.of()));
    stubAnswer("The policies differ.");

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Compare these policies\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.steps.length()").value(6))
        .andExpect(jsonPath("$.maxSteps").value(6));

    verify(plannerChat).answerWithSchema(anyString(), anyString(), anyString());
    verify(plannerChat).modelId();
    verify(comparison).compare(compareRequest, WORKSPACE_ID);
    verify(retriever).retrieve(new RetrievalRequest("Compare these policies",
        List.of("first policy", "second policy", "policy differences"), WORKSPACE_ID,
        new DocumentStore.DocumentFilter(null, null)));
    verify(generator).generate(any(), any());
    verifyNoMoreInteractions(plannerChat, comparison, retriever, generator);
  }

  @Test
  void stopsWithoutReplanningWhenNoEvidenceIsFound() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["missing topic"],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));
    when(retriever.retrieve(any())).thenReturn(new RetrievalResult(List.of(), 0));

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find something\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("I could not find an answer in the indexed sources."));

    verify(plannerChat).answerWithSchema(anyString(), anyString(), anyString());
    verify(plannerChat).modelId();
    verify(retriever).retrieve(any());
    verifyNoMoreInteractions(plannerChat, retriever);
    verifyNoInteractions(generator, comparison);
  }

  @Test
  void rejectsUnknownComparisonDocumentIdsBeforeCallingTools() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["policy"],
            "firstDocumentId":"manual-1","secondDocumentId":"not-in-workspace",
            "comparisonRationale":"Compare documents"
            """));

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Compare documents\"}"))
        .andExpect(status().isBadGateway());

    verifyNoInteractions(retriever, generator, comparison);
  }

  @Test
  void deduplicatesRepeatedPlannerSearchesBeforeCallingRetrieval() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["exact match","exact match","related topic"],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));
    stubAnswer("Answer");

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find this\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.steps[2].tool").value("workspace-search"))
        .andExpect(jsonPath("$.steps[3].tool").value("workspace-search"))
        .andExpect(jsonPath("$.steps[4].tool").value("evidence-and-answer"));

    verify(retriever).retrieve(new RetrievalRequest("Find this", List.of("exact match", "related topic"),
        WORKSPACE_ID, new DocumentStore.DocumentFilter(null, null)));
  }

  @Test
  void rejectsPlansExceedingTheSearchBoundWithoutRunningRetrieval() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["one","two","three","four"],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find something\"}"))
        .andExpect(status().isBadGateway());

    verify(plannerChat).answerWithSchema(anyString(), anyString(), anyString());
    verifyNoMoreInteractions(plannerChat);
    verifyNoInteractions(retriever, generator, comparison);
  }

  @Test
  void rejectsBlankPlannerQueriesWithoutRunningRetrieval() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn(plan("""
            "searchQueries":["  "],
            "firstDocumentId":null,"secondDocumentId":null,"comparisonRationale":null
            """));

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find something\"}"))
        .andExpect(status().isBadGateway());

    verifyNoInteractions(retriever, generator, comparison);
  }

  @Test
  void rejectsUnknownPlannerJsonFieldsAsBadGatewayWithoutRunningTools() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenReturn("""
            {"searchQueries":["one"],"firstDocumentId":null,"secondDocumentId":null,
             "comparisonRationale":null,"unexpected":"value"}
            """);

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find something\"}"))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.error").value("Agent planner returned invalid structured output"));

    verifyNoInteractions(retriever, generator, comparison);
  }

  @Test
  void rejectsBlankAndOversizedAgentQuestionsAtTheHttpBoundary() throws Exception {
    mvc.perform(post("/api/agent/query").contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\" \"}"))
        .andExpect(status().isBadRequest());
    mvc.perform(post("/api/agent/query").contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"" + "x".repeat(10_001) + "\"}"))
        .andExpect(status().isBadRequest());

    verifyNoInteractions(plannerChat, documents, retriever, generator, comparison);
  }

  @Test
  void surfacesAnUnavailablePlannerInsteadOfSilentlyCallingAnotherModel() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenThrow(new IllegalStateException("planner provider unavailable"));

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find something\"}"))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.error").value("planner unavailable"));

    verifyNoInteractions(retriever, generator, comparison);
  }

  @Test
  void reportsAnUnavailableLocalPlannerAsServiceUnavailable() throws Exception {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenThrow(new AgentPlanner.PlannerUnavailableException("local planner unavailable",
            new IllegalStateException("connection refused")));

    mvc.perform(post("/api/agent/query")
            .header("X-Workspace-ID", WORKSPACE_HEADER)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Find something\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.error").value("Agent planner is unavailable"));

    verifyNoInteractions(retriever, generator, comparison);
  }

  @Test
  void recordsPlannerFailureThroughItsTranslatedException() {
    when(plannerChat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenThrow(new AgentPlanner.PlannerUnavailableException("local planner unavailable",
            new IllegalStateException("connection refused")));
    try (var context = QueryDiagnosticContext.open()) {
      Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() ->
          agent.query(new ApiModels.AgentQueryRequest("Find something", null, null, null), WORKSPACE_ID));
      org.assertj.core.api.Assertions.assertThat(failure).isInstanceOf(ResponseStatusException.class);
      org.assertj.core.api.Assertions.assertThat(context.failureStage(failure)).isEqualTo("plan");
      org.assertj.core.api.Assertions.assertThat(context.failureStageDurationMs(failure)).isGreaterThanOrEqualTo(0);
    }
  }

  private static String plan(String fields) {
    return "{%s}".formatted(fields);
  }

  @RestControllerAdvice
  static class ValidationAdvice {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> invalidRequest() {
      return ResponseEntity.badRequest().body(Map.of("error", "invalid request"));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> responseStatus(ResponseStatusException exception) {
      return ResponseEntity.status(exception.getStatusCode())
          .body(Map.of("error", exception.getReason() == null ? "request failed" : exception.getReason()));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> plannerFailure() {
      return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", "planner unavailable"));
    }
  }
}
