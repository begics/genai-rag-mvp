package com.begics.rag.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.IndexingController;
import com.begics.rag.api.PipelineInfoController;
import com.begics.rag.api.WorkspaceController;
import com.begics.rag.contract.ApiModels.PipelineInfoResponse;
import com.begics.rag.document.IndexedDocumentService;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.service.EvaluationAblation;
import com.begics.rag.service.PipelineInfoService;
import com.begics.rag.preparation.StorageQuotaService;
import com.begics.rag.service.WorkspaceAccessService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Qualifier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        IndexingController.class, PipelineInfoController.class, WorkspaceController.class,
        com.begics.rag.api.DocumentOriginalController.class
}, properties = {"rag.evaluation.ablation.enabled=true", "rag.evaluation.ablation.arm=A1"})
@Import({SecurityConfiguration.class, EvaluationAblation.class})
@Tag("security")
class DocumentSecurityTest {
    private static final UUID WORKSPACE_ID = UUID.randomUUID();

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private IndexingJobService jobs;

    @MockitoBean
    private WorkspaceAccessService workspaces;

    @MockitoBean
    private com.begics.rag.service.IdempotentCreations creations;

    @MockitoBean
    private PipelineInfoService pipelineInfo;

    @MockitoBean
    private IndexedDocumentService documents;

    @MockitoBean
    private StorageQuotaService storage;

    @MockitoBean
    private com.begics.rag.document.DocumentOriginalService originals;

    @MockitoBean
    @Qualifier("apiJwtDecoder")
    private JwtDecoder apiJwtDecoder;

    @Test
    void rejectsUnauthenticatedIndexingJobRequests() throws Exception {
        mvc.perform(get("/api/indexing-jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/pipeline-info")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/page-access")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/page-access").with(oidcLogin()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/page-access").with(oidcLogin().authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"))))
                .andExpect(status().isNoContent());
    }

    @Test
    void reportsTheActiveAblationArmToAuthenticatedCallers() throws Exception {
        mvc.perform(get("/api/pipeline-info").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Rag-Evaluation-Ablation-Arm", "A1"));
    }

    @Test
    void limitedUsersCanUseWorkspaceApisButNotPageAccess() throws Exception {
        when(workspaces.list(any())).thenReturn(List.of());
        when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
        when(jobs.recent(WORKSPACE_ID)).thenReturn(List.of());
        mvc.perform(get("/api/workspaces").with(oidcLogin()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/indexing-jobs").with(oidcLogin()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/page-access").with(oidcLogin()))
                .andExpect(status().isForbidden());
    }

    @Test
    void signedInUsersWithoutFullAccessCanOpenAnOriginalPdfButAnonymousCallersCannot() throws Exception {
        UUID document = UUID.randomUUID();
        when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
        when(originals.openPdf(WORKSPACE_ID, document)).thenReturn(new com.begics.rag.document.DocumentOriginalService
                .OriginalPdf("a.pdf", 5, new java.io.ByteArrayInputStream("%PDF-".getBytes())));

        mvc.perform(get("/api/documents/" + document + "/original"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/documents/" + document + "/original").with(oidcLogin()))
                .andExpect(status().isOk());
    }

    @Test
    void anUnchangedJobListIsAnsweredWithNotModifiedAndStaysOutOfTheBrowserCache() throws Exception {
        when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
        when(jobs.recent(WORKSPACE_ID)).thenReturn(List.of());
        var first = mvc.perform(get("/api/indexing-jobs").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn().getResponse();
        String etag = first.getHeader("ETag");
        org.assertj.core.api.Assertions.assertThat(etag).isNotBlank();

        mvc.perform(get("/api/indexing-jobs").with(oidcLogin()).header("If-None-Match", etag))
                .andExpect(status().isNotModified());
        mvc.perform(get("/api/indexing-jobs").with(oidcLogin()).header("If-None-Match", "\"stale\""))
                .andExpect(status().isOk());
    }

    @Test
    void limitedUsersCanCancelAJobInTheirWorkspace() throws Exception {
        when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
        UUID job = UUID.randomUUID();

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/indexing-jobs/" + job + "/cancel")
                        .with(oidcLogin()).with(org.springframework.security.test.web.servlet.request
                                .SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isOk());

        verify(jobs).cancel(job, WORKSPACE_ID);
    }

    @Test
    void limitedUsersCannotReadAnotherUsersWorkspace() throws Exception {
        String otherWorkspace = UUID.randomUUID().toString();
        when(workspaces.resolve(any(), org.mockito.ArgumentMatchers.eq(otherWorkspace)))
                .thenThrow(new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "Workspace access denied"));
        mvc.perform(get("/api/indexing-jobs").header("X-Workspace-ID", otherWorkspace).with(oidcLogin()))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(jobs);
    }

    @Test
    void resolvesWorkspaceForAuthenticatedIndexingJobRequests() throws Exception {
        when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
        when(jobs.recent(WORKSPACE_ID)).thenReturn(List.of());

        mvc.perform(get("/api/indexing-jobs").with(oidcLogin().authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"))))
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
    void protectsFileData() throws Exception {
        mvc.perform(get("/api/workspaces")).andExpect(status().isUnauthorized());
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
    void contentSecurityPolicyAllowsOnlySameOriginScriptsAndStyles() throws Exception {
        String policy = Files.readString(Path.of("../../frontend-service/nginx/security-headers.conf"));
        String backendPolicy = mvc.perform(get("/api/pipeline-info").with(oidcLogin()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getHeader("Content-Security-Policy");
        org.assertj.core.api.Assertions.assertThat(backendPolicy).isNotNull();

        for (String csp : List.of(policy, backendPolicy)) {
            org.assertj.core.api.Assertions.assertThat(csp)
                    .contains("script-src 'self';", "style-src 'self';", "frame-ancestors 'none'")
                    .doesNotContain("'sha256-", "'unsafe-inline'");
        }

        Pattern inlineBlock = Pattern.compile("<(script|style)(\\s[^>]*)?>(.*?)</\\1>", Pattern.DOTALL);
        Pattern inlineAttribute = Pattern.compile("\\s(style|on[a-z]+)\\s*=", Pattern.CASE_INSENSITIVE);
        try (var pages = Files.list(Path.of("../../frontend-service/public"))) {
            for (Path page : pages.filter(file -> file.toString().endsWith(".html")).toList()) {
                String html = Files.readString(page);
                Matcher matcher = inlineBlock.matcher(html);
                while (matcher.find()) {
                    String attributes = matcher.group(2) == null ? "" : matcher.group(2);
                    org.assertj.core.api.Assertions.assertThat(attributes)
                            .as("inline <%s> block in %s", matcher.group(1), page.getFileName())
                            .containsPattern("\\bsrc\\s*=");
                }
                org.assertj.core.api.Assertions.assertThat(inlineAttribute.matcher(html).find())
                        .as("inline style or event-handler attribute in %s", page.getFileName())
                        .isFalse();
            }
        }
    }
}
