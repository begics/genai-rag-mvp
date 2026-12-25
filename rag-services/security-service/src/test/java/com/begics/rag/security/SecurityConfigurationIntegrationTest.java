package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

@SpringBootTest(properties = {
    "server.servlet.session.cookie.secure=false",
    "spring.security.oauth2.client.registration.keycloak.client-id=test-client",
    "spring.security.oauth2.client.provider.keycloak.authorization-uri=http://localhost/authorize",
    "spring.security.oauth2.client.provider.keycloak.token-uri=http://localhost/token",
    "spring.security.oauth2.client.provider.keycloak.user-info-uri=http://localhost/userinfo",
    "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=http://localhost/jwks",
    "spring.security.oauth2.client.provider.keycloak.issuer-uri=http://localhost/realms/rag",
    "spring.security.oauth2.client.provider.keycloak.end-session-uri=http://localhost/logout"
})
@AutoConfigureMockMvc
@Tag("security")
class SecurityConfigurationIntegrationTest {
  private static HttpServer backend;
  private static final AtomicReference<String> authorization = new AtomicReference<>();
  private static final AtomicReference<String> workspaceHeader = new AtomicReference<>();
  private static final java.util.concurrent.atomic.AtomicLong uploadedBytes = new java.util.concurrent.atomic.AtomicLong(-1);
  private static final int CONCURRENT = 12;
  private static final java.util.concurrent.CountDownLatch allArrived = new java.util.concurrent.CountDownLatch(CONCURRENT);

  @Autowired
  private MockMvc mvc;

  @MockitoBean GithubOrganizationAdmission githubOrganizationAdmission;

  @MockitoBean(name = "apiJwtDecoder")
  private JwtDecoder apiJwtDecoder;

  @Autowired
  private ClientRegistrationRepository registrations;

  @BeforeEach
  void enableGithubMembershipCheck() {
    when(githubOrganizationAdmission.enabled()).thenReturn(true);
  }

  @BeforeAll
  static void startBackend() throws IOException {
    if (backend != null) {
      return;
    }
    backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    backend.createContext("/api/limits", exchange -> {
      authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      byte[] body = "{\"ok\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(HttpStatus.OK.value(), body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    backend.createContext("/api/storage", exchange -> {
      exchange.getResponseHeaders().set("ETag", "\"list-v1\"");
      if ("\"list-v1\"".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
        exchange.sendResponseHeaders(HttpStatus.NOT_MODIFIED.value(), -1);
      } else {
        byte[] body = "{\"files\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(HttpStatus.OK.value(), body.length);
        exchange.getResponseBody().write(body);
      }
      exchange.close();
    });
    backend.createContext("/api/documents", exchange -> {
      exchange.sendResponseHeaders(HttpStatus.OK.value(), -1);
      exchange.close();
    });
    backend.createContext("/api/workspaces", exchange -> {
      authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      exchange.getResponseBody();
      exchange.sendResponseHeaders(HttpStatus.CREATED.value(), -1);
      exchange.close();
    });
    backend.createContext("/api/uploads", exchange -> {
      authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      workspaceHeader.set(exchange.getRequestHeaders().getFirst("X-Workspace-ID"));
      uploadedBytes.set(exchange.getRequestBody().readAllBytes().length);
      exchange.sendResponseHeaders(HttpStatus.CREATED.value(), -1);
      exchange.close();
    });
    backend.createContext("/api/indexing-jobs", exchange -> {
      authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      workspaceHeader.set(exchange.getRequestHeaders().getFirst("X-Workspace-ID"));
      exchange.sendResponseHeaders(HttpStatus.ACCEPTED.value(), -1);
      exchange.close();
    });
    // Answers only once every concurrent request is in, so a pool smaller than CONCURRENT would time out.
    backend.createContext("/api/feedback/summary", exchange -> {
      allArrived.countDown();
      boolean together;
      try {
        together = allArrived.await(10, java.util.concurrent.TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        together = false;
      }
      exchange.sendResponseHeaders(together ? HttpStatus.OK.value() : HttpStatus.SERVICE_UNAVAILABLE.value(), -1);
      exchange.close();
    });
    backend.createContext("/api/query/stream", exchange -> {
      exchange.getRequestBody().readAllBytes();
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream;charset=UTF-8");
      exchange.sendResponseHeaders(HttpStatus.OK.value(), 0);
      var out = exchange.getResponseBody();
      for (String frame : List.of("event: draft\ndata: {\"text\":\"Reset \"}\n\n",
          "event: draft\ndata: {\"text\":\"it.\"}\n\n", "event: result\ndata: {\"answer\":\"Reset it.\"}\n\n")) {
        out.write(frame.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.flush();
      }
      exchange.close();
    });
    backend.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    backend.start();
  }

  @AfterAll
  static void stopBackend() {
    backend.stop(0);
  }

  @DynamicPropertySource
  static void backendUri(DynamicPropertyRegistry registry) {
    if (backend == null) {
      try {
        startBackend();
      } catch (IOException exception) {
        throw new IllegalStateException(exception);
      }
    }
    registry.add("RAG_BACKEND_URI",
        () -> "http://127.0.0.1:" + backend.getAddress().getPort());
  }

  private static org.springframework.test.web.servlet.ResultActions problem(
      org.springframework.test.web.servlet.ResultActions result, int status, String code, String message)
      throws Exception {
    return result.andExpect(status().is(status))
        .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("application/problem+json")))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().exists("X-Error-ID"))
        .andExpect(jsonPath("$.status").value(status))
        .andExpect(jsonPath("$.code").value(code))
        .andExpect(jsonPath("$.detail").value(message))
        .andExpect(jsonPath("$.message").value(message))
        .andExpect(jsonPath("$.errorId").isNotEmpty());
  }

  @Test
  void securityRejectionsCarryTheSameProblemBodyAsOtherApiErrors() throws Exception {
    String signIn = "Your session has expired. Sign in again.";
    String denied = "You do not have permission for this action.";
    String csrf = "The page's security token has expired. Reload the page and try again.";
    // Browser chain: no session, a session without the right, and a missing or stale CSRF token.
    problem(mvc.perform(get("/api/limits")), 401, "AUTHENTICATION_REQUIRED", signIn);
    problem(mvc.perform(get("/security/me")), 401, "AUTHENTICATION_REQUIRED", signIn);
    // A script's fetch may send a browser Accept header; these paths still answer with a problem, not a redirect.
    for (String path : List.of("/api/limits", "/security/me", "/security/csrf", "/security/page-access")) {
      problem(mvc.perform(get(path).accept(org.springframework.http.MediaType.TEXT_HTML)),
          401, "AUTHENTICATION_REQUIRED", signIn);
    }
    problem(mvc.perform(get("/api/budget/requests").with(oidcLogin())), 403, "ACCESS_DENIED", denied);
    problem(mvc.perform(post("/api/query").with(oidcLogin())), 403, "ACCESS_DENIED", csrf);
    problem(mvc.perform(post("/api/query").with(oidcLogin())
        .cookie(new Cookie("XSRF-TOKEN", "current")).header("X-XSRF-TOKEN", "stale")), 403, "ACCESS_DENIED", csrf);
    // Bearer chain: a valid token that lacks full access.
    token("broker-admin", List.of("ADMIN"), "broker");
    problem(mvc.perform(get("/api/admin/provider-usage").header("Authorization", "Bearer broker-admin")),
        403, "ACCESS_DENIED", denied);
    // A token the decoder refuses keeps the standard challenge and gains the body.
    when(apiJwtDecoder.decode("expired-token"))
        .thenThrow(new org.springframework.security.oauth2.jwt.BadJwtException("Jwt expired"));
    problem(mvc.perform(get("/api/limits").header("Authorization", "Bearer expired-token")),
        401, "AUTHENTICATION_REQUIRED", signIn)
        .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.containsString("invalid_token")));
    // Each rejection has its own reference.
    String first = mvc.perform(get("/api/limits")).andReturn().getResponse().getHeader("X-Error-ID");
    String second = mvc.perform(get("/api/limits")).andReturn().getResponse().getHeader("X-Error-ID");
    assertThat(first).isNotEqualTo(second);
  }

  @Test
  void aPageVisitWithoutASessionIsStillSentToSignIn() throws Exception {
    mvc.perform(get("/files").accept(org.springframework.http.MediaType.TEXT_HTML))
        .andExpect(status().is3xxRedirection())
        .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/oauth2/authorization/")));
  }

  @Test
  void rejectsUnauthenticatedApiRequestsAtTheGateway() throws Exception {
    mvc.perform(get("/api/limits")).andExpect(status().isUnauthorized());
  }

  @Test
  void returnsStatusCodesForAnonymousPageAuthorizationChecks() throws Exception {
    mvc.perform(get("/security/me")).andExpect(status().isUnauthorized());
    mvc.perform(get("/security/page-access")).andExpect(status().isUnauthorized());
  }

  @Test
  void preservesValidatedBearerTokenForTheBackend() throws Exception {
    token("agent-token", List.of("USER"), "broker");
    mvc.perform(get("/api/limits").header("Authorization", "Bearer agent-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ok").value(true));
    assertThat(authorization.get()).isEqualTo("Bearer agent-token");
    verify(githubOrganizationAdmission).isAdmitted(
        "http://localhost/realms/rag|agent-token-subject", "agent-token");
  }

  @Test
  void relaysTheEtagAndANotModifiedAnswerForAListRequest() throws Exception {
    token("agent-token", List.of("USER"), "broker");
    mvc.perform(get("/api/storage").header("Authorization", "Bearer agent-token"))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"list-v1\""));
    mvc.perform(get("/api/storage").header("Authorization", "Bearer agent-token")
            .header("If-None-Match", "\"list-v1\""))
        .andExpect(status().isNotModified())
        .andExpect(header().string("ETag", "\"list-v1\""));
  }

  @Test
  void rejectsBrokeredBearerRequestsWithoutActiveOrganizationMembership() throws Exception {
    token("unapproved-token", List.of("USER"), "broker");
    when(githubOrganizationAdmission.isAdmitted(
        "http://localhost/realms/rag|unapproved-token-subject", "unapproved-token"))
        .thenReturn(false);
    authorization.set(null);

    mvc.perform(get("/api/limits").header("Authorization", "Bearer unapproved-token"))
        .andExpect(status().isForbidden());

    assertThat(authorization.get()).isNull();
  }

  @Test
  void doesNotCallGithubMembershipForNonBrokerTokens() throws Exception {
    token("local-token", List.of("USER"), "local");

    mvc.perform(get("/api/limits").header("Authorization", "Bearer local-token"))
        .andExpect(status().isOk());

    verify(githubOrganizationAdmission, never()).isAdmitted(
        "http://localhost/realms/rag|local-token-subject", "local-token");
  }

  @Test
  void rejectsMixedSessionAndBearerCredentials() throws Exception {
    token("mixed-token", List.of("USER"), "broker");
    mvc.perform(get("/api/limits")
            .cookie(new Cookie("SECURITYSESSION", "session-value"))
            .header("Authorization", "Bearer mixed-token"))
        .andExpect(status().isBadRequest())
        .andExpect(MockMvcResultMatchers.status().reason(
            "Bearer authorization cannot be combined with a browser session"));
  }

  @Test
  void requiresFullAccessForAdministrativeApiRoutes() throws Exception {
    token("broker-admin", List.of("ADMIN"), "broker");
    mvc.perform(get("/api/admin/provider-usage")
            .header("Authorization", "Bearer broker-admin"))
        .andExpect(status().isForbidden());
  }

  @Test
  void signedInUsersWithoutFullAccessMayReadStatisticsAndCancelJobsButNotUseTheBudget() throws Exception {
    token("limited-user", List.of("USER"), "broker");
    mvc.perform(get("/api/documents/doc-1/statistics").header("Authorization", "Bearer limited-user"))
        .andExpect(status().isOk());
    mvc.perform(post("/api/indexing-jobs/job-1/cancel").header("Authorization", "Bearer limited-user"))
        .andExpect(status().is2xxSuccessful());
    // Marking a newer version of one's own document is workspace-scoped, like deleting an upload.
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .put("/api/documents/doc-1/replaced-by").header("Authorization", "Bearer limited-user")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"documentId\":null}"))
        .andExpect(status().is2xxSuccessful());
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .put("/api/documents/doc-1/other").header("Authorization", "Bearer limited-user"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/budget/requests").header("Authorization", "Bearer limited-user"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/documents/reindex-embeddings").header("Authorization", "Bearer limited-user"))
        .andExpect(status().isForbidden());
  }

  @Test
  void onlyFullAccessUsersMayImportPapers() throws Exception {
    token("limited-user", List.of("USER"), "broker");
    // Full access is granted to administrators who signed in locally, not by a realm role of that name.
    token("full-user", List.of("ADMIN"), "local");
    for (String path : List.of("/api/uploads/arxiv", "/api/uploads/doi")) {
      mvc.perform(post(path).header("Authorization", "Bearer limited-user"))
          .andExpect(status().isForbidden());
      authorization.set(null);
      mvc.perform(post(path).header("Authorization", "Bearer full-user"))
          .andExpect(status().is2xxSuccessful());
      assertThat(authorization.get()).as(path).startsWith("Bearer ");
    }
  }

  @Test
  void servesIdentityAndPagePolicyFromTheBrowserSession() throws Exception {
    mvc.perform(get("/security/me").with(oidcLogin().authorities(
            new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.subject").isNotEmpty())
        .andExpect(jsonPath("$.authorities").isArray());
    mvc.perform(get("/security/page-access").with(oidcLogin().authorities(
            new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))))
        .andExpect(status().isForbidden());
    mvc.perform(get("/security/page-access").with(oidcLogin().authorities(
            new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FULL_ACCESS"))))
        .andExpect(status().isNoContent());
  }

  @Test
  void issuesCsrfTokensForAuthenticatedBrowserSessions() throws Exception {
    mvc.perform(get("/security/csrf").with(oidcLogin()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.token").isNotEmpty());
  }

  @Test
  void requiresCsrfForAuthenticatedStateChangingBrowserRequests() throws Exception {
    mvc.perform(post("/api/query").with(oidcLogin()))
        .andExpect(status().isForbidden());
  }

  @Test
  void browserLogoutDelegatesToKeycloak() throws Exception {
    mvc.perform(post("/logout")
            .with(csrf())
            .with(oidcLogin().clientRegistration(
                registrations.findByRegistrationId("keycloak"))))
        .andExpect(status().is3xxRedirection())
        .andExpect(header().string("Location",
            org.hamcrest.Matchers.containsString("/logout")))
        .andExpect(header().string("Location",
            org.hamcrest.Matchers.containsString("post_logout_redirect_uri")));
  }

  @Test
  void jsonBrowserLogoutReturnsNoContentWithLogoutLocation() throws Exception {
    mvc.perform(post("/logout")
            .header("Accept", "application/json")
            .with(csrf())
            .with(oidcLogin().clientRegistration(
                registrations.findByRegistrationId("keycloak"))))
        .andExpect(status().isNoContent())
        .andExpect(header().string("X-Logout-Location",
            org.hamcrest.Matchers.containsString("/logout")));
  }

  @Test
  void acceptsAnExplicitCsrfTokenForBrowserRequests() throws Exception {
    mvc.perform(post("/api/workspaces").with(oidcLogin()).with(csrf()))
        .andExpect(status().isCreated());
    assertThat(authorization.get()).startsWith("Bearer ");
  }

  @Test
  void relaysWorkflowPostsAfterObtainingACsrfToken() throws Exception {
    var csrfResult = mvc.perform(get("/security/csrf").with(oidcLogin()))
        .andExpect(status().isOk()).andReturn();
    String token = com.jayway.jsonpath.JsonPath.read(
        csrfResult.getResponse().getContentAsString(), "$.token");
    assertThat(token).isNotBlank();
    for (String path : List.of("/api/uploads/batch", "/api/indexing-jobs/s3",
        "/api/indexing-jobs/job-1/approve")) {
      workspaceHeader.set(null);
      mvc.perform(post(path).with(oidcLogin()).with(csrf())
              .header("X-Workspace-ID", "workspace-1"))
          .andExpect(status().is2xxSuccessful());
      assertThat(workspaceHeader.get()).as(path).isEqualTo("workspace-1");
      assertThat(authorization.get()).startsWith("Bearer ");
    }
  }

  @Test
  void relaysManyRequestsToTheBackendAtTheSameTime() throws Exception {
    List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
    try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < CONCURRENT; i++) {
        results.add(threads.submit(() -> mvc.perform(get("/api/feedback/summary").with(oidcLogin()))
            .andReturn().getResponse().getStatus()));
      }
      for (var result : results) {
        assertThat(result.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(HttpStatus.OK.value());
      }
    }
  }

  @Test
  void relaysAStreamedAnswerAndALargeUploadUnchanged() throws Exception {
    var stream = mvc.perform(post("/api/query/stream").with(oidcLogin()).with(csrf())
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"question\":\"How?\"}"))
        .andExpect(status().isOk()).andReturn();
    if (stream.getRequest().isAsyncStarted()) stream.getAsyncResult();
    assertThat(stream.getResponse().getContentAsString())
        .isEqualTo("event: draft\ndata: {\"text\":\"Reset \"}\n\nevent: draft\ndata: {\"text\":\"it.\"}\n\n"
            + "event: result\ndata: {\"answer\":\"Reset it.\"}\n\n");

    byte[] body = new byte[3 * 1024 * 1024];
    new java.util.Random(7).nextBytes(body);
    uploadedBytes.set(-1);
    mvc.perform(post("/api/uploads/batch").with(oidcLogin()).with(csrf()).header("X-Workspace-ID", "workspace-1")
            .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM).content(body))
        .andExpect(status().isCreated());
    assertThat(uploadedBytes.get()).isEqualTo(body.length);
  }

  @Test
  void theGatewayRelaysWithApacheHttpClient(
      @Autowired org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder<?> builder) {
    assertThat(builder).isInstanceOf(org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder.class);
    assertThat(builder.build()).isInstanceOf(org.springframework.http.client.HttpComponentsClientHttpRequestFactory.class);
  }

  @Test
  void rejectsWorkflowPostsWithAStaleOrMissingCsrfToken() throws Exception {
    for (String path : List.of("/api/workspaces", "/api/uploads/batch", "/api/indexing-jobs/s3")) {
      mvc.perform(post(path).with(oidcLogin())
              .cookie(new Cookie("XSRF-TOKEN", "current"))
              .header("X-XSRF-TOKEN", "stale"))
          .andExpect(status().isForbidden());
      mvc.perform(post(path).with(oidcLogin())).andExpect(status().isForbidden());
    }
  }

  @Test
  @WithMockUser(roles = "FULL_ACCESS")
  void unknownProtectedPathsStayFailClosed() throws Exception {
    mvc.perform(get("/api/unknown"))
        .andExpect(status().isUnauthorized());
  }

  private void token(String value, List<String> roles, String origin) {
    Instant now = Instant.now();
    when(apiJwtDecoder.decode(value)).thenReturn(Jwt.withTokenValue(value)
        .header("alg", "none")
        .issuer("http://localhost/realms/rag")
        .claim("sub", value + "-subject")
        .claim("aud", List.of("rag-api"))
        .claim("realm_access", Map.of("roles", roles))
        .claim("rag_authentication_origin", origin)
        .issuedAt(now)
        .expiresAt(now.plusSeconds(60))
        .build());
    when(githubOrganizationAdmission.isAdmitted(
        "http://localhost/realms/rag|" + value + "-subject", value)).thenReturn(true);
  }
}
