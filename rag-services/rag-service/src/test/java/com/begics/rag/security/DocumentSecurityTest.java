package com.begics.rag.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.HomeController;
import com.begics.rag.api.IndexingController;
import com.begics.rag.api.PipelineInfoController;
import com.begics.rag.api.WorkspaceController;
import com.begics.rag.contract.ApiModels.PipelineInfoResponse;
import com.begics.rag.document.IndexedDocumentService;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.document.InvoiceExtractionService;
import com.begics.rag.service.PipelineInfoService;
import com.begics.rag.preparation.StorageQuotaService;
import com.begics.rag.service.WorkspaceAccessService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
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
        IndexingController.class, HomeController.class, PipelineInfoController.class, WorkspaceController.class
}, properties = {
        "spring.security.oauth2.client.registration.keycloak.client-id=test-client",
        "spring.security.oauth2.client.provider.keycloak.authorization-uri=http://localhost:8180/realms/rag/protocol/openid-connect/auth",
        "spring.security.oauth2.client.provider.keycloak.token-uri=http://localhost:8180/realms/rag/protocol/openid-connect/token",
        "spring.security.oauth2.client.provider.keycloak.user-info-uri=http://localhost:8180/realms/rag/protocol/openid-connect/userinfo",
        "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=http://localhost:8180/realms/rag/protocol/openid-connect/certs"
})
@Import(SecurityConfiguration.class)
@Tag("security")
class DocumentSecurityTest {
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
    private JwtDecoder jwtDecoder;

    @Test
    void rejectsUnauthenticatedIndexingJobRequests() throws Exception {
        mvc.perform(get("/api/indexing-jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/pipeline-info")).andExpect(status().isUnauthorized());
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
    void backendDoesNotServeFrontendRoutes() throws Exception {
        for (String path : List.of("/", "/files", "/index.html", "/files.html", "/files.css", "/demo.html")) {
            mvc.perform(get(path))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(oidcLogin()))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void protectsFileDataAndProvidesThePublicSignInFlow() throws Exception {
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
                "No chat", "offline", "Fixed planner", "Search", 1, null, null, "Unavailable", java.util.List.of()));

        mvc.perform(get("/api/pipeline-info").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("Offline"))
                .andExpect(jsonPath("$.transcriptionService").value("Unavailable"));
    }

    @Test
    void contentSecurityPolicyHashesMatchInlineUiBlocks() throws Exception {
        String html = Files.readString(Path.of("../../frontend-service/public/index.html"));
        String policy = Files.readString(Path.of("../../frontend-service/nginx/security-headers.conf"));
        String backendPolicy = mvc.perform(get("/files/sign-in"))
                .andExpect(status().is3xxRedirection())
                .andReturn()
                .getResponse()
                .getHeader("Content-Security-Policy");
        org.assertj.core.api.Assertions.assertThat(backendPolicy).isNotNull();

        for (String tag : List.of("script", "style")) {
            Matcher matcher = Pattern.compile("<" + tag + "(\\s[^>]*)?>(.*?)</" + tag + ">",
                    Pattern.DOTALL).matcher(html);
            int inlineBlocks = 0;
            while (matcher.find()) {
                String attributes = matcher.group(1) == null ? "" : matcher.group(1);
                if (attributes.matches("(?s).*\\bsrc\\s*=.*")) {
                    continue;
                }
                inlineBlocks++;
                String digest = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(
                                matcher.group(2).getBytes(StandardCharsets.UTF_8)));
                String hashSource = "'sha256-" + digest + "'";
                org.assertj.core.api.Assertions.assertThat(policy).contains(hashSource);
                org.assertj.core.api.Assertions.assertThat(backendPolicy).contains(hashSource);
            }
            org.assertj.core.api.Assertions.assertThat(inlineBlocks)
                    .as("inline %s block exists", tag).isPositive();
        }
        org.assertj.core.api.Assertions.assertThat(policy).contains("frame-ancestors 'none'");
    }
}
