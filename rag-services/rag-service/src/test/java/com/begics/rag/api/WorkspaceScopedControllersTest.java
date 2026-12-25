package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.contract.ApiModels.AgentQueryRequest;
import com.begics.rag.contract.ApiModels.AgentQueryResponse;
import com.begics.rag.contract.ApiModels.AnswerFeedbackRequest;
import com.begics.rag.contract.ApiModels.AnswerFeedbackSummaryResponse;
import com.begics.rag.contract.ApiModels.DocumentContentResponse;
import com.begics.rag.contract.ApiModels.ImprovementEventResponse;
import com.begics.rag.contract.ApiModels.IndexedDocumentResponse;
import com.begics.rag.contract.ApiModels.KnowledgeGapResponse;
import com.begics.rag.contract.ApiModels.OpsReadinessResponse;
import com.begics.rag.contract.ApiModels.OpsReadinessState;
import com.begics.rag.contract.ApiModels.PromptVersionResponse;
import com.begics.rag.contract.ApiModels.RetrievalConfigRequest;
import com.begics.rag.contract.ApiModels.RetrievalConfigResponse;
import com.begics.rag.contract.ApiModels.RetrievalRecommendationDecision;
import com.begics.rag.contract.ApiModels.RetrievalRecommendationDecisionRequest;
import com.begics.rag.contract.ApiModels.RetrievalRecommendationResponse;
import com.begics.rag.contract.ApiModels.SelfImprovementCycleResponse;
import com.begics.rag.contract.ApiModels.StorageUsageResponse;
import com.begics.rag.preparation.StorageQuotaService;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.improvement.AnswerFeedbackService;
import com.begics.rag.document.DocumentContentService;
import com.begics.rag.document.IndexedDocumentService;
import com.begics.rag.improvement.PromptVersionService;
import com.begics.rag.improvement.SelfImprovementService;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.service.WorkspaceAccessService.Workspace;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorkspaceScopedControllersTest {
  private static final UUID WORKSPACE_ID = UUID.randomUUID();
  private static final String WORKSPACE_HEADER = WORKSPACE_ID.toString();
  private static final Authentication USER =
      new TestingAuthenticationToken("user-1", "n/a", "ROLE_USER", "ROLE_ADMIN");

  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final DocumentContentService content = mock(DocumentContentService.class);
  private final IndexedDocumentService documents = mock(IndexedDocumentService.class);
  private final StorageQuotaService storage = mock(StorageQuotaService.class);
  private final AnswerFeedbackService feedback = mock(AnswerFeedbackService.class);
  private final SelfImprovementService selfImprovement = mock(SelfImprovementService.class);
  private final PromptVersionService promptVersions = mock(PromptVersionService.class);
  private final QueryCoordinator coordinator = mock(QueryCoordinator.class);
  private final com.begics.rag.service.QueryDiagnosticsService diagnostics =
      mock(com.begics.rag.service.QueryDiagnosticsService.class);
  private final com.begics.rag.service.OpsMetricsService opsMetrics =
      mock(com.begics.rag.service.OpsMetricsService.class);
  private final com.begics.rag.service.OpsReadinessService readiness =
      mock(com.begics.rag.service.OpsReadinessService.class);
  private final com.begics.rag.service.OpsIncidentService incidents =
      mock(com.begics.rag.service.OpsIncidentService.class);
  private final com.begics.rag.service.IdempotentCreations creations = new com.begics.rag.service.IdempotentCreations(
      mock(org.springframework.jdbc.core.JdbcTemplate.class), workspaces, incidents);
  private final com.begics.rag.service.FollowUpSuggestions suggestions =
      mock(com.begics.rag.service.FollowUpSuggestions.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
      new DocumentController(content, workspaces, documents),
      new WorkspaceController(workspaces, documents, storage, creations),
      new FeedbackController(feedback, workspaces),
      new SelfImprovementController(selfImprovement, promptVersions, workspaces),
      new AgentController(coordinator, workspaces, tools.jackson.databind.json.JsonMapper.builder().build(),
          new com.begics.rag.service.OpsQueryRecorder(mock(com.begics.rag.store.OpsMetricsStore.class))),
      new QueryDiagnosticsController(diagnostics, workspaces, suggestions),
      new OpsMetricsController(opsMetrics, workspaces),
      new OpsReadinessController(readiness),
      new OpsIncidentController(incidents, workspaces, creations)).build();

  @BeforeEach
  void resolveTheRequestedWorkspace() {
    when(workspaces.resolve(USER, WORKSPACE_HEADER)).thenReturn(WORKSPACE_ID);
  }

  @Test
  void suggestsFollowUpsForTheAnswerRecordedInTheResolvedWorkspace() throws Exception {
    UUID id = UUID.randomUUID();
    var sources = java.util.List.of(new com.begics.rag.contract.ApiModels.SourceReference("d", "a.pdf", 0, "x", null));
    var metadata = new com.begics.rag.contract.ApiModels.ExecutionMetadata("m", null, "g", false, null, null, "SUPPORTED");
    when(diagnostics.answered(WORKSPACE_ID, id)).thenReturn(new com.begics.rag.service.QueryDiagnosticsService.Answered(
        "Q?", new com.begics.rag.contract.ApiModels.QueryResponse("A [1].", sources, metadata)));
    when(suggestions.suggest("Q?", "A [1].", sources, metadata)).thenReturn(java.util.List.of("Next?"));

    mvc.perform(asUser(post("/api/query-diagnostics/{id}/follow-ups", id)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.questions[0]").value("Next?"));
  }

  @Test
  void readsDiagnosticsOnlyThroughTheResolvedWorkspace() throws Exception {
    UUID id = UUID.randomUUID();
    when(diagnostics.find(WORKSPACE_ID, id))
        .thenReturn(tools.jackson.databind.json.JsonMapper.builder().build().readTree("{\"verification\":\"REJECTED\"}"));
    mvc.perform(get("/api/query-diagnostics/" + id).principal(USER)
        .header("X-Workspace-ID", WORKSPACE_HEADER))
        .andExpect(status().isOk()).andExpect(jsonPath("$.verification").value("REJECTED"));
    verify(diagnostics).find(WORKSPACE_ID, id);
  }

  @Test
  void readsOpsMetricsOnlyThroughTheResolvedWorkspace() throws Exception {
    mvc.perform(asUser(get("/api/ops/metrics")).param("days", "14"))
        .andExpect(status().isOk());
    verify(opsMetrics).metrics(WORKSPACE_ID, 14);
  }

  @Test
  void returnsOnlyNormalizedReadinessAndItsCheckTime() throws Exception {
    Instant checkedAt = Instant.parse("2026-12-07T20:00:00Z");
    when(readiness.readiness()).thenReturn(new OpsReadinessResponse(OpsReadinessState.HEALTHY, checkedAt));

    mvc.perform(get("/api/ops/readiness").principal(USER))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("HEALTHY"))
        .andExpect(jsonPath("$.checkedAt").value("2026-12-07T20:00:00Z"))
        .andExpect(jsonPath("$.components").doesNotExist());
    verify(readiness).readiness();
  }

  @Test
  void rejectsOpsMetricsForAnUnauthorizedWorkspace() throws Exception {
    String otherWorkspace = UUID.randomUUID().toString();
    when(workspaces.resolve(USER, otherWorkspace))
        .thenThrow(new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.FORBIDDEN));
    mvc.perform(get("/api/ops/metrics").principal(USER).header("X-Workspace-ID", otherWorkspace))
        .andExpect(status().isForbidden());
    verifyNoInteractions(opsMetrics);
  }

  @Test
  void validatesAndScopesIncidentRequests() throws Exception {
    UUID id = UUID.randomUUID();
    when(incidents.create(any(), any(), any())).thenReturn(id);
    String valid = "{\"stage\":\"unknown\",\"symptom\":\"Failure\",\"cause\":\"\","
        + "\"action\":\"\",\"verification\":\"\",\"followUp\":\"\",\"status\":\"OPEN\"}";
    mvc.perform(json(post("/api/ops/incidents"), valid))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(id.toString()));
    verify(incidents).create(org.mockito.ArgumentMatchers.eq(WORKSPACE_ID),
        org.mockito.ArgumentMatchers.eq("user-1"), any());
    mvc.perform(json(post("/api/ops/incidents"), valid.replace("Failure", " ")))
        .andExpect(status().isBadRequest());
    String forbidden = UUID.randomUUID().toString();
    when(workspaces.resolve(USER, forbidden)).thenThrow(
        new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
    mvc.perform(get("/api/ops/incidents").principal(USER).header("X-Workspace-ID", forbidden))
        .andExpect(status().isForbidden());
  }

  @Test
  void readsDocumentContentFromTheResolvedWorkspace() throws Exception {
    UUID documentId = UUID.randomUUID();
    when(content.read(WORKSPACE_ID, documentId, 2, "needle"))
        .thenReturn(new DocumentContentResponse(documentId.toString(), "a.txt", "hay needle", 4));

    mvc.perform(asUser(get("/api/documents/" + documentId + "/content"))
            .param("chunk", "2").param("excerpt", "needle"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.filename").value("a.txt"))
        .andExpect(jsonPath("$.matchOffset").value(4));
  }

  @Test
  void marksAReplacedVersionInTheResolvedWorkspaceAndClearsTheMark() throws Exception {
    UUID older = UUID.randomUUID();
    UUID newer = UUID.randomUUID();
    when(documents.markReplaced(WORKSPACE_ID, older, newer))
        .thenReturn(new IndexedDocumentResponse(older.toString(), "v3.txt", 2, newer.toString()));
    when(documents.markReplaced(WORKSPACE_ID, older, null))
        .thenReturn(new IndexedDocumentResponse(older.toString(), "v3.txt", 2));

    mvc.perform(json(put("/api/documents/" + older + "/replaced-by"), "{\"documentId\":\"" + newer + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.replacedBy").value(newer.toString()));
    mvc.perform(json(put("/api/documents/" + older + "/replaced-by"), "{\"documentId\":null}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.replacedBy").doesNotExist());
    mvc.perform(json(put("/api/documents/" + older + "/replaced-by"), "{\"documentId\":\"nope\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void rejectsMalformedDocumentContentRequests() throws Exception {
    mvc.perform(asUser(get("/api/documents/not-a-uuid/content")).param("chunk", "1"))
        .andExpect(status().isBadRequest());
    mvc.perform(asUser(get("/api/documents/" + UUID.randomUUID() + "/content")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(content);
  }

  @Test
  void documentComparisonEndpointIsRemoved() throws Exception {
    mvc.perform(json(post("/api/documents/compare"),
            "{\"firstKey\":\"uploads/a.txt\",\"secondKey\":\"uploads/b.txt\"}"))
        .andExpect(status().isNotFound());
  }

  @Test
  void describesTheCurrentUserWithSortedAuthorities() throws Exception {
    mvc.perform(asUser(get("/api/me")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.subject").value("user-1"))
        .andExpect(jsonPath("$.authorities[0]").value("ROLE_ADMIN"))
        .andExpect(jsonPath("$.authorities[1]").value("ROLE_USER"));
  }

  @Test
  void listsAndCreatesWorkspacesForTheCurrentUser() throws Exception {
    when(workspaces.list(USER)).thenReturn(List.of(new Workspace(WORKSPACE_ID, "Personal workspace", "OWNER")));
    when(workspaces.create(USER, "Team")).thenReturn(new Workspace(WORKSPACE_ID, "Team", "OWNER"));

    mvc.perform(asUser(get("/api/workspaces")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].name").value("Personal workspace"));
    mvc.perform(json(post("/api/workspaces"), "{\"name\":\"Team\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.role").value("OWNER"));
    mvc.perform(json(post("/api/workspaces"), "{\"name\":\"" + "x".repeat(121) + "\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void listsDocumentsAndStorageUsageOfTheResolvedWorkspace() throws Exception {
    when(documents.list(WORKSPACE_ID)).thenReturn(List.of(new IndexedDocumentResponse("doc-1", "a.txt", 3)));
    when(storage.usage("user-1", WORKSPACE_ID)).thenReturn(new StorageUsageResponse(10, 100, 5, 100, List.of()));

    mvc.perform(asUser(get("/api/documents")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].chunks").value(3));
    mvc.perform(asUser(get("/api/storage")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.s3UsedBytes").value(10))
        .andExpect(jsonPath("$.indexUsedBytes").value(5));
  }

  @Test
  void storesFeedbackForTheSubmittingUserAndSummarizesIt() throws Exception {
    when(feedback.summary(WORKSPACE_ID)).thenReturn(new AnswerFeedbackSummaryResponse(4, 3, 1, 75.0));

    mvc.perform(json(post("/api/feedback"), "{\"question\":\"q\",\"answer\":\"a\",\"helpful\":true}"))
        .andExpect(status().isNoContent());
    verify(feedback).save(new AnswerFeedbackRequest("q", "a", true, null, null), WORKSPACE_ID, "user-1");
    mvc.perform(asUser(get("/api/feedback/summary")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.helpfulRatePercent").value(75.0));
    mvc.perform(json(post("/api/feedback"), "{\"question\":\" \",\"answer\":\"a\",\"helpful\":true}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void runsSelfImprovementAndReadsItsStateWithDefaultLimits() throws Exception {
    when(selfImprovement.runCycle(WORKSPACE_ID))
        .thenReturn(new SelfImprovementCycleResponse(2, Map.of("RETRIEVAL_MISS", 2), 1, UUID.randomUUID()));
    when(selfImprovement.knowledgeGaps(WORKSPACE_ID, 20))
        .thenReturn(List.of(new KnowledgeGapResponse("billing", "How do refunds work?", 3)));
    when(selfImprovement.events(WORKSPACE_ID, 5))
        .thenReturn(List.of(new ImprovementEventResponse("RETRIEVAL_RECOMMENDED", "raised", Instant.EPOCH)));
    when(selfImprovement.retrievalConfig(WORKSPACE_ID)).thenReturn(new RetrievalConfigResponse(5, 20));
    UUID recommendationId = UUID.randomUUID();
    var recommendation = new RetrievalRecommendationResponse(recommendationId,
        new RetrievalConfigResponse(5, 20), new RetrievalConfigResponse(6, 30),
        "PENDING", Instant.EPOCH, null, null);
    when(selfImprovement.retrievalRecommendations(WORKSPACE_ID, 20)).thenReturn(List.of(recommendation));
    when(selfImprovement.decideRetrievalRecommendation(WORKSPACE_ID, recommendationId,
        new RetrievalRecommendationDecisionRequest(RetrievalRecommendationDecision.APPLY), "user-1"))
        .thenReturn(recommendation);

    mvc.perform(json(post("/api/self-improvement/cycle"), "{}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.failureModes.RETRIEVAL_MISS").value(2));
    mvc.perform(asUser(get("/api/self-improvement/knowledge-gaps")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].topic").value("billing"));
    mvc.perform(asUser(get("/api/self-improvement/events")).param("limit", "5"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].eventType").value("RETRIEVAL_RECOMMENDED"));
    mvc.perform(asUser(get("/api/self-improvement/retrieval-config")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.candidateResults").value(20));
    mvc.perform(asUser(get("/api/self-improvement/retrieval-recommendations")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].status").value("PENDING"));
    mvc.perform(json(post("/api/self-improvement/retrieval-recommendations/" + recommendationId + "/decision"),
        "{\"decision\":\"APPLY\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(recommendationId.toString()));
    verify(selfImprovement).decideRetrievalRecommendation(WORKSPACE_ID, recommendationId,
        new RetrievalRecommendationDecisionRequest(RetrievalRecommendationDecision.APPLY), "user-1");
  }

  @Test
  void updatesRetrievalConfigOnlyWithinItsBounds() throws Exception {
    when(selfImprovement.updateRetrievalConfig(WORKSPACE_ID, new RetrievalConfigRequest(8, 40)))
        .thenReturn(new RetrievalConfigResponse(8, 40));

    mvc.perform(json(post("/api/self-improvement/retrieval-config"), "{\"maxResults\":8,\"candidateResults\":40}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.maxResults").value(8));
    mvc.perform(json(post("/api/self-improvement/retrieval-config"), "{\"maxResults\":21,\"candidateResults\":40}"))
        .andExpect(status().isBadRequest());
    mvc.perform(json(post("/api/self-improvement/retrieval-config"), "{\"maxResults\":8,\"candidateResults\":4}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void managesPromptVersionsOfTheResolvedWorkspace() throws Exception {
    when(promptVersions.list(WORKSPACE_ID))
        .thenReturn(List.of(new PromptVersionResponse("v2", "Be concise.", "CHALLENGER")));

    mvc.perform(asUser(get("/api/self-improvement/prompts")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].status").value("CHALLENGER"));
    mvc.perform(json(post("/api/self-improvement/prompts"), "{\"version\":\"v2\",\"instruction\":\"Be concise.\"}"))
        .andExpect(status().isNoContent());
    verify(promptVersions).addChallenger(WORKSPACE_ID, "v2", "Be concise.");
    mvc.perform(asUser(post("/api/self-improvement/prompts/promote")).param("version", "v2"))
        .andExpect(status().isNoContent());
    verify(promptVersions).promote(WORKSPACE_ID, "v2");
    mvc.perform(json(post("/api/self-improvement/prompts"), "{\"version\":\"v3\",\"instruction\":\" \"}"))
        .andExpect(status().isBadRequest());
    mvc.perform(asUser(post("/api/self-improvement/prompts/promote")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void answersAgentQueriesAndRejectsBlankQuestions() throws Exception {
    when(coordinator.agentQuery(any(AgentQueryRequest.class), org.mockito.ArgumentMatchers.eq(WORKSPACE_ID), any(),
        org.mockito.ArgumentMatchers.anyBoolean()))
        .thenReturn(new AgentQueryResponse("agent answer", List.of(), List.of(), 4));

    mvc.perform(json(post("/api/agent/query"), "{\"question\":\"Compare the contracts\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("agent answer"))
        .andExpect(jsonPath("$.maxSteps").value(4));
    mvc.perform(json(post("/api/agent/query"), "{\"question\":\"\"}"))
        .andExpect(status().isBadRequest());
  }


  private static MockHttpServletRequestBuilder asUser(MockHttpServletRequestBuilder request) {
    return request.principal(USER).header("X-Workspace-ID", WORKSPACE_HEADER);
  }

  private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
    return asUser(request).contentType(MediaType.APPLICATION_JSON).content(body);
  }
}
