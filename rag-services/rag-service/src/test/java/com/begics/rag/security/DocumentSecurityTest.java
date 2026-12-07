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
    @Qualifier("oidcAccessTokenDecoder")
    private JwtDecoder oidcAccessTokenDecoder;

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
    void protectsFileDataAndProvidesThePublicSignInFlow() throws Exception {
        mvc.perform(get("/api/workspaces")).andExpect(status().isUnauthorized());
        var signIn = mvc.perform(get("/files/sign-in"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth2/authorization/keycloak"))
                .andReturn();
        org.assertj.core.api.Assertions.assertThat(signIn.getRequest().getSession(false)
                .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isEqualTo("files");
    }

    @Test
    void signInOnlyAcceptsKnownDestinations() throws Exception {
        for (String key : List.of("assistant", "files", "ops")) {
            var result = mvc.perform(get("/sign-in").param("returnTo", key))
                    .andExpect(redirectedUrl("/oauth2/authorization/keycloak")).andReturn();
            org.assertj.core.api.Assertions.assertThat(result.getRequest().getSession(false)
                    .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isEqualTo(key);
        }
        var result = mvc.perform(get("/sign-in").param("returnTo", "https://evil.example/"))
                .andExpect(redirectedUrl("/oauth2/authorization/keycloak")).andReturn();
        org.assertj.core.api.Assertions.assertThat(result.getRequest().getSession(false)
                .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isEqualTo("assistant");
        org.assertj.core.api.Assertions.assertThat(SignInReturnPath.pathFor("assistant")).isEqualTo("/assistant");
        org.assertj.core.api.Assertions.assertThat(SignInReturnPath.pathFor("https://evil.example/"))
                .isEqualTo("/assistant");
    }

    @Test
    void failedAuthenticationGoesToPublicFailurePageAndClearsReturnPath() throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "files");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        new ApplicationAuthenticationFailureHandler().onAuthenticationFailure(request, response,
                new org.springframework.security.authentication.BadCredentialsException("failed"));
        org.assertj.core.api.Assertions.assertThat(response.getRedirectedUrl()).isEqualTo("/login-failed.html");
        org.assertj.core.api.Assertions.assertThat(request.getSession()
                .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isNull();
    }

    @Test
    void successfulAuthenticationReturnsToAnAllowlistedPage() throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "assistant");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var authentication = new org.springframework.security.authentication.TestingAuthenticationToken(
                "admin", null, "ROLE_FULL_ACCESS");
        new ApplicationAuthenticationSuccessHandler().onAuthenticationSuccess(
                request, response, authentication);
        org.assertj.core.api.Assertions.assertThat(response.getRedirectedUrl()).isEqualTo("/assistant");
        org.assertj.core.api.Assertions.assertThat(request.getSession()
                .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isNull();
    }

    @Test
    void limitedLoginGoesToAssistant() throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "files");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var authentication = new org.springframework.security.authentication.TestingAuthenticationToken(
                "github-user", null, "ROLE_USER");
        new ApplicationAuthenticationSuccessHandler().onAuthenticationSuccess(request, response, authentication);
        org.assertj.core.api.Assertions.assertThat(response.getRedirectedUrl()).isEqualTo("/assistant");
        org.assertj.core.api.Assertions.assertThat(request.getSession()
                .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isNull();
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
        String backendPolicy = mvc.perform(get("/files/sign-in"))
                .andExpect(status().is3xxRedirection())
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
