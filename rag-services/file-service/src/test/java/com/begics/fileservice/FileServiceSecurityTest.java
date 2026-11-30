package com.begics.fileservice;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.HomeController;
import com.begics.rag.api.IndexingController;
import com.begics.rag.api.PipelineInfoController;
import com.begics.rag.api.WorkspaceController;
import com.begics.rag.contract.ApiModels.PipelineInfoResponse;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.internal.InternalApprovedChunksController;
import com.begics.rag.security.SecurityConfiguration;
import com.begics.rag.service.IndexedDocumentService;
import com.begics.rag.service.IndexingJobService;
import com.begics.rag.service.InvoiceExtractionService;
import com.begics.rag.service.PipelineInfoService;
import com.begics.rag.service.StorageQuotaService;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        IndexingController.class, HomeController.class, PipelineInfoController.class, WorkspaceController.class,
        InternalApprovedChunksController.class
}, properties = {
        "app.file-service.enabled=true",
        "app.internal-service.enabled=true",
        "app.internal-service.token=test-internal-service-token",
        "spring.security.oauth2.client.registration.keycloak.client-id=test-client",
        "spring.security.oauth2.client.provider.keycloak.authorization-uri=http://localhost:8180/realms/rag/protocol/openid-connect/auth",
        "spring.security.oauth2.client.provider.keycloak.token-uri=http://localhost:8180/realms/rag/protocol/openid-connect/token",
        "spring.security.oauth2.client.provider.keycloak.user-info-uri=http://localhost:8180/realms/rag/protocol/openid-connect/userinfo",
        "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=http://localhost:8180/realms/rag/protocol/openid-connect/certs"
})
@Import(SecurityConfiguration.class)
@Tag("security")
class FileServiceSecurityTest {
    private static final UUID WORKSPACE_ID = UUID.randomUUID();

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private IndexingJobService jobs;

    @MockitoBean
    private InvoiceExtractionService invoices;

    @MockitoBean
    private WorkspaceAccessService workspaces;

    @MockitoBean
    private PipelineInfoService pipelineInfo;

    @MockitoBean
    private IndexedDocumentService documents;

    @MockitoBean
    private StorageQuotaService storage;

    @MockitoBean
    private IndexingJobStore indexingJobs;

    @MockitoBean
    private S3ObjectWriter objects;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void rejectsUnauthenticatedIndexingJobRequests() throws Exception {
        mvc.perform(get("/api/indexing-jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/pipeline-info")).andExpect(status().isUnauthorized());
    }

    @Test
    void requiresTheInternalServiceTokenForApprovedChunkRequests() throws Exception {
        UUID jobId = UUID.randomUUID();

        mvc.perform(get("/internal/indexing/jobs/{jobId}/approved-chunks", jobId)
                        .queryParam("workspaceId", WORKSPACE_ID.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/indexing/jobs/{jobId}/approved-chunks", jobId)
                        .queryParam("workspaceId", WORKSPACE_ID.toString())
                        .header("Authorization", "Bearer incorrect-token"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(indexingJobs, objects);
    }

    @Test
    void servesApprovedChunksToTheAuthenticatedRagService() throws Exception {
        UUID jobId = UUID.randomUUID();
        String chunksRef = "approved-chunks/" + WORKSPACE_ID + "/" + jobId + ".json";
        IndexingChunkArtifact artifact = new IndexingChunkArtifact(
                WORKSPACE_ID, jobId, List.of(new IndexingChunk(0, "approved passage")));
        when(indexingJobs.get(jobId, WORKSPACE_ID)).thenReturn(java.util.Optional.of(new IndexingJob(
                jobId, "source.txt", null, null, "PROCESSING", Stage.CHUNKING, 0, null,
                "INDEX", WORKSPACE_ID, "[]", Instant.now(), "uploader", "owner", Instant.now(),
                null, null, null, null, null, 0, null, null, chunksRef)));
        when(objects.readApprovedChunks(chunksRef, WORKSPACE_ID, jobId)).thenReturn(artifact);

        mvc.perform(get("/internal/indexing/jobs/{jobId}/approved-chunks", jobId)
                        .queryParam("workspaceId", WORKSPACE_ID.toString())
                        .header("Authorization", "Bearer test-internal-service-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(WORKSPACE_ID.toString()))
                .andExpect(jsonPath("$.indexingJobId").value(jobId.toString()))
                .andExpect(jsonPath("$.chunks[0].sequence").value(0))
                .andExpect(jsonPath("$.chunks[0].content").value("approved passage"));

        verify(indexingJobs).get(jobId, WORKSPACE_ID);
        verify(objects).readApprovedChunks(chunksRef, WORKSPACE_ID, jobId);
    }

    @Test
    void resolvesWorkspaceForAuthenticatedIndexingJobRequests() throws Exception {
        when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
        when(jobs.recent(WORKSPACE_ID)).thenReturn(List.of());

        mvc.perform(get("/api/indexing-jobs").with(oidcLogin()))
                .andExpect(status().isOk());

        verify(workspaces).resolve(any(), isNull());
        verify(jobs).recent(WORKSPACE_ID);
    }

    @Test
    void servesPublicUiRoutesWithRestrictiveSecurityHeaders() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"))
                .andExpect(header().string("Content-Security-Policy",
                        org.hamcrest.Matchers.containsString("frame-ancestors 'none'")));

        mvc.perform(get("/files"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/files.html"));

        mvc.perform(get("/demo.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "The model does not discover or launch arbitrary tools")));
    }

    @Test
    void protectsFileDataAndProvidesThePublicSignInFlow() throws Exception {
        mvc.perform(get("/files.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Document library")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/files/sign-in")));
        mvc.perform(get("/files.css")).andExpect(status().isOk());
        mvc.perform(get("/files.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/api/storage")));
        mvc.perform(get("/api/workspaces")).andExpect(status().isUnauthorized());
        var signIn = mvc.perform(get("/files/sign-in"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth2/authorization/keycloak"))
                .andReturn();
        org.assertj.core.api.Assertions.assertThat(signIn.getRequest().getSession(false)
                .getAttribute("workspaceFilesLoginReturn")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void returnsPipelineConfigurationOnlyToAuthenticatedUsers() throws Exception {
        when(pipelineInfo.current()).thenReturn(new PipelineInfoResponse(
                "Offline", "No embeddings", "offline", 2, "Pass-through", "offline",
                "No chat", "offline", "Fixed planner", "Search", 1, null, null, "Unavailable"));

        mvc.perform(get("/api/pipeline-info").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("Offline"))
                .andExpect(jsonPath("$.transcriptionService").value("Unavailable"));
    }

    @Test
    void contentSecurityPolicyHashesMatchInlineUiBlocks() throws Exception {
        var response = mvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse();
        String policy = response.getHeader("Content-Security-Policy");
        org.assertj.core.api.Assertions.assertThat(policy).isNotNull();
        String html;
        try (var stream = getClass().getResourceAsStream("/static/index.html")) {
            org.assertj.core.api.Assertions.assertThat(stream).isNotNull();
            html = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }

        for (String tag : List.of("script", "style")) {
            Matcher matcher = Pattern.compile("<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">",
                    Pattern.DOTALL).matcher(html);
            org.assertj.core.api.Assertions.assertThat(matcher.find())
                    .as("inline %s block exists", tag).isTrue();
            String digest = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(
                            matcher.group(1).getBytes(StandardCharsets.UTF_8)));
            org.assertj.core.api.Assertions.assertThat(policy).contains("'sha256-" + digest + "'");
        }
    }
}
