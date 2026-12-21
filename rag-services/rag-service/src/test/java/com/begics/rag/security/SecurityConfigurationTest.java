package com.begics.rag.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.CsrfController;
import com.begics.rag.api.AgentController;
import com.begics.rag.api.FeedbackController;
import com.begics.rag.api.PipelineInfoController;
import com.begics.rag.api.RagController;
import com.begics.rag.api.ProviderUsageController;
import com.begics.rag.api.SelfImprovementController;
import com.begics.rag.contract.ApiModels.AgentQueryResponse;
import com.begics.rag.contract.ApiModels.AgentStepResponse;
import com.begics.rag.contract.ApiModels.AnswerFeedbackSummaryResponse;
import com.begics.rag.contract.ApiModels.QueryRequest;
import com.begics.rag.contract.ApiModels.QueryResponse;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.improvement.AnswerFeedbackService;
import com.begics.rag.service.PipelineInfoService;
import com.begics.rag.improvement.PromptVersionService;
import com.begics.rag.document.RagDocumentAccessService;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.RagService;
import com.begics.rag.service.ProviderUsageReportService;
import com.begics.rag.improvement.SelfImprovementService;
import com.begics.rag.service.WorkspaceAccessService;

import java.time.Instant;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(controllers = {
        RagController.class, AgentController.class, FeedbackController.class,
        PipelineInfoController.class, SelfImprovementController.class, ProviderUsageController.class,
        com.begics.rag.api.OpsMetricsController.class,
        com.begics.rag.api.OpsReadinessController.class,
        com.begics.rag.api.OpsIncidentController.class, com.begics.rag.api.UserBudgetController.class
})
@Tag("security")
@Import({SecurityConfiguration.class, CsrfController.class, com.begics.rag.service.OpsQueryRecorder.class,
        com.begics.rag.service.EvaluationAblation.class})
class SecurityConfigurationTest {
    private static final UUID WORKSPACE_ID = UUID.fromString("37cbf0e2-8657-40f8-8933-8161f14a46e1");

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private QueryCoordinator queryCoordinator;

    @MockitoBean
    private com.begics.rag.store.OpsMetricsStore opsMetricsStore;

    @MockitoBean
    private com.begics.rag.service.OpsMetricsService opsMetricsService;

    @MockitoBean
    private com.begics.rag.service.OpsReadinessService opsReadinessService;

    @MockitoBean
    private com.begics.rag.service.OpsIncidentService opsIncidentService;

    @MockitoBean
    private ProviderUsageReportService usageReports;

    @MockitoBean
    private com.begics.rag.service.UserBudgetService budgetService;

    @MockitoBean
    private WorkspaceAccessService workspaces;

    @MockitoBean
    private com.begics.rag.service.IdempotentCreations creations;

    @MockitoBean
    private AnswerFeedbackService answerFeedbackService;

    @MockitoBean
    private PipelineInfoService pipelineInfoService;


    @MockitoBean
    private PromptVersionService promptVersionService;

    @MockitoBean
    private SelfImprovementService selfImprovementService;

    @MockitoBean
    @Qualifier("apiJwtDecoder")
    private JwtDecoder apiJwtDecoder;

    @MockitoBean
    private RagDocumentAccessService ragDocumentAccessService;

    @MockitoBean
    private DocumentRiskScreening documentRiskScreening;

    @MockitoBean
    private SpeechTranscription speechTranscription;

    @MockitoBean
    private EmbeddingModel embeddingModel;


    @Test
    void omitsTheAblationArmWhenDisabled() throws Exception {
        mvc.perform(get("/api/pipeline-info").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Rag-Evaluation-Ablation-Arm"));
    }

    @Test
    void rejectsUnauthenticatedApiRequests() throws Exception {
        mvc.perform(get("/api/ops/metrics"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ops/incidents"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ops/readiness"))
                .andExpect(status().isUnauthorized());
        mvc.perform(withCsrf(post("/api/query"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"test\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void securityRejectionsCarryTheSameProblemBodyAsOtherApiErrors() throws Exception {
        var anonymous = mvc.perform(get("/api/ops/metrics")).andExpect(status().isUnauthorized());
        var limited = mvc.perform(get("/api/admin/provider-usage").with(oidcLogin().authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        var noToken = mvc.perform(post("/api/query").with(oidcLogin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"test\"}"))
                .andExpect(status().isForbidden());
        for (var result : List.of(anonymous, limited, noToken)) {
            result.andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("application/problem+json")))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().exists("X-Error-ID"))
                    .andExpect(jsonPath("$.errorId").isNotEmpty())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.emptyString())));
        }
        when(apiJwtDecoder.decode("expired-token"))
                .thenThrow(new org.springframework.security.oauth2.jwt.BadJwtException("Jwt expired"));
        mvc.perform(get("/api/ops/metrics").header("Authorization", "Bearer expired-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.containsString("invalid_token")))
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("application/problem+json")))
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.errorId").isNotEmpty());
        anonymous.andExpect(jsonPath("$.status").value(401)).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        limited.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value("You do not have permission for this action."));
        noToken.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Reload the page")));
    }

    @Test
    void restrictsUsageReportsToAdministrators() throws Exception {
        mvc.perform(get("/api/admin/provider-usage"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/provider-usage")
                        .with(oidcLogin().authorities(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/provider-usage")
                        .with(oidcLogin().authorities(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"),
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"))))
                .andExpect(status().isOk());
    }

    @Test
    void protectsOpsReadinessWithFullAccess() throws Exception {
        when(opsReadinessService.readiness()).thenReturn(new com.begics.rag.contract.ApiModels.OpsReadinessResponse(
                com.begics.rag.contract.ApiModels.OpsReadinessState.HEALTHY, Instant.parse("2026-12-07T20:00:00Z")));

        mvc.perform(get("/api/ops/readiness").with(oidcLogin().authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/ops/readiness").with(fullAccessLogin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("HEALTHY"))
                .andExpect(jsonPath("$.checkedAt").value("2026-12-07T20:00:00Z"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void restrictsBudgetDecisionsToAdministrators() throws Exception {
        String path = "/api/admin/budgets/requests/" + UUID.randomUUID() + "/approve";
        mvc.perform(withCsrf(post(path))).andExpect(status().isUnauthorized());
        mvc.perform(withCsrf(post(path)).with(oidcLogin().authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        mvc.perform(withCsrf(post(path)).with(oidcLogin().authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"))))
                .andExpect(status().isNoContent());
    }

    @Test
    void associatesProviderWorkWithAuthenticatedUserAndClearsContext() throws Exception {
        when(budgetService.summary(any())).thenAnswer(invocation -> {
            org.assertj.core.api.Assertions.assertThat(com.begics.rag.observability.BudgetUserContext.current())
                .isEqualTo(invocation.getArgument(0));
            return new com.begics.rag.service.UserBudgetService.Summary(null, java.math.BigDecimal.ZERO, 0, 0);
        });
        mvc.perform(get("/api/budget").with(fullAccessLogin()))
                .andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(com.begics.rag.observability.BudgetUserContext.current()).isNull();
    }

    @Test
    void acceptsAuthenticatedOidcQueryAndAppliesSecurityHeaders() throws Exception {
        when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE_ID);
        when(queryCoordinator.answer(any(QueryCommand.class)))
                .thenReturn(new QueryResponse("answer", List.of()));

        mvc.perform(withCsrf(post("/api/query")
                        .with(fullAccessLogin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"test\"}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("answer"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy",
                        org.hamcrest.Matchers.containsString("frame-ancestors 'none'")))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
                .andExpect(header().string("Permissions-Policy",
                        "camera=(), microphone=(), geolocation=()"));
    }

    @Test
    void requiresCsrfForAuthenticatedStateChangingRequests() throws Exception {
        mvc.perform(post("/api/ops/incidents").with(oidcLogin())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/query")
                        .with(oidcLogin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"test\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void acceptsBearerApiRequestsWithoutBrowserCsrfTokens() throws Exception {
        when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE_ID);
        when(queryCoordinator.answer(any(QueryCommand.class)))
                .thenReturn(new QueryResponse("answer", List.of()));
        Instant now = Instant.now();
        when(apiJwtDecoder.decode("test-token")).thenReturn(Jwt.withTokenValue("test-token")
                .header("alg", "none")
                .claim("sub", "agent-sub")
                .claim("aud", List.of("rag-api"))
                .claim("realm_access", Map.of("roles", List.of("ADMIN")))
                .claim("rag_authentication_origin", "local")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .build());

        mvc.perform(post("/api/query")
                        .header("Authorization", "Bearer test-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"test\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void allowsBrokeredAssistantQueriesButDeniesAdministrativeApis() throws Exception {
        Instant now = Instant.now();
        when(apiJwtDecoder.decode("github-token")).thenReturn(Jwt.withTokenValue("github-token")
                .header("alg", "none")
                .claim("sub", "linked-admin")
                .claim("aud", List.of("rag-api"))
                .claim("realm_access", Map.of("roles", List.of("ADMIN", "FULL_ACCESS")))
                .claim("rag_authentication_origin", "broker")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .build());

        mvc.perform(get("/api/ops/metrics").header("Authorization", "Bearer github-token"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/provider-usage").header("Authorization", "Bearer github-token"))
                .andExpect(status().isForbidden());
        when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE_ID);
        when(queryCoordinator.answer(any(QueryCommand.class)))
                .thenReturn(new QueryResponse("answer", List.of()));
        mvc.perform(post("/api/query").header("Authorization", "Bearer github-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"test\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("answer"));
        mvc.perform(get("/api/csrf").header("Authorization", "Bearer github-token"))
                .andExpect(status().isOk());
    }

    @Test
    void deniesFullAccessWhenProviderTrackingIsMissing() {
        var authorities = new HashSet<GrantedAuthority>();
        authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"));
        authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"));
        SecurityConfiguration.addFullAccess(authorities, Map.of());
        org.assertj.core.api.Assertions.assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ADMIN");
    }

    @Test
    void requiresBothLocalOriginAndAdminRoleForFullAccess() {
        for (Object origin : List.of("broker", "LOCAL", "", 1)) {
            var authorities = new HashSet<GrantedAuthority>();
            authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"));
            SecurityConfiguration.addFullAccess(authorities, Map.of("rag_authentication_origin", origin));
            org.assertj.core.api.Assertions.assertThat(authorities)
                    .extracting(GrantedAuthority::getAuthority).doesNotContain("ROLE_FULL_ACCESS");
        }
        var nonAdmin = new HashSet<GrantedAuthority>();
        nonAdmin.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"));
        SecurityConfiguration.addFullAccess(nonAdmin, Map.of("rag_authentication_origin", "local"));
        org.assertj.core.api.Assertions.assertThat(nonAdmin)
                .extracting(GrantedAuthority::getAuthority).doesNotContain("ROLE_FULL_ACCESS");
        var admin = new HashSet<GrantedAuthority>();
        admin.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"));
        SecurityConfiguration.addFullAccess(admin, Map.of("rag_authentication_origin", "local"));
        org.assertj.core.api.Assertions.assertThat(admin)
                .extracting(GrantedAuthority::getAuthority).contains("ROLE_FULL_ACCESS");
    }

    @Test
    void runsAgentQueriesAndFeedbackSummaryWithinTheAuthenticatedWorkspace() throws Exception {
        when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE_ID);
        when(queryCoordinator.agentQuery(any(), eq(WORKSPACE_ID), any(), anyBoolean())).thenReturn(new AgentQueryResponse(
                "Grounded answer", List.of(), List.of(
                new AgentStepResponse("planner", "completed", "Plan the task", "Selected one search query.", 2)),
                5));
        when(answerFeedbackService.summary(WORKSPACE_ID))
                .thenReturn(new AnswerFeedbackSummaryResponse(10, 7, 3, 70.0));

        mvc.perform(withCsrf(post("/api/agent/query").with(fullAccessLogin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Where is the policy?\"}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Grounded answer"))
                .andExpect(jsonPath("$.steps[0].tool").value("planner"))
                .andExpect(jsonPath("$.maxSteps").value(5));
        mvc.perform(get("/api/feedback/summary").with(fullAccessLogin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalResponses").value(10))
                .andExpect(jsonPath("$.helpfulRatePercent").value(70.0));
    }

    @Test
    void theFeedbackGoldenDraftNeedsFullAccess() throws Exception {
        mvc.perform(get("/api/feedback/golden-draft")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/feedback/golden-draft").with(oidcLogin())).andExpect(status().isForbidden());
        when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE_ID);
        when(answerFeedbackService.goldenDraft(WORKSPACE_ID, 50)).thenReturn(java.util.Map.of("version", 1));
        mvc.perform(get("/api/feedback/golden-draft").with(fullAccessLogin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void issuesCsrfTokensForAuthenticatedBrowsers() throws Exception {
        mvc.perform(get("/api/csrf").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty());
    }

    @Test
    void mapsOnlyValidKeycloakRealmRolesToAuthorities() {
        var authorities = new HashSet<GrantedAuthority>();
        SecurityConfiguration.addRealmRoles(authorities, Map.of(
                "roles", List.of("USER", "ADMIN", "invalid role", 17)));

        org.assertj.core.api.Assertions.assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN");
    }

    private static MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request) {
        return request.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf());
    }

    private static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor fullAccessLogin() {
        return oidcLogin().authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"));
    }
}
