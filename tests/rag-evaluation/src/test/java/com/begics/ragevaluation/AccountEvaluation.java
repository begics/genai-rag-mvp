package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Sign-in, role and workspace-isolation suites for the Keycloak and GitHub accounts. */
final class AccountEvaluation {
  private AccountEvaluation() {}

  /**
   * Checks the Keycloak test accounts: each can sign in, is an ordinary user and not an administrator,
   * owns a personal workspace, and cannot reach a workspace created by another account. No model calls.
   */
  static void runTestUsersEvaluation(RagEvaluationSession admin) {
    assertTrue(authorities(admin).contains("ROLE_ADMIN"), "The administrator must hold the ADMIN role.");
    assertBrowserLoginLifecycle(admin, "KEYCLOAK_ADMIN_USERNAME", "KEYCLOAK_ADMIN_PASSWORD", true);
    assertTrue(admin.hasAccount("KEYCLOAK_TEST_USER_1_USERNAME", "KEYCLOAK_TEST_USER_1_PASSWORD"),
        "Set KEYCLOAK_TEST_USER_1_USERNAME and KEYCLOAK_TEST_USER_1_PASSWORD and redeploy.");
    assertBrowserLoginLifecycle(admin, "KEYCLOAK_TEST_USER_1_USERNAME", "KEYCLOAK_TEST_USER_1_PASSWORD", false);
    String adminWorkspace = admin.createWorkspace("JUnit admin-only " + UUID.randomUUID());

    try (RagEvaluationSession first = RagEvaluationSession.openAs(
        "KEYCLOAK_TEST_USER_1_USERNAME", "KEYCLOAK_TEST_USER_1_PASSWORD")) {
      String firstSubject = assertOrdinaryUser(first, admin);
      assertEquals(403, first.apiStatus("GET", "/api/documents", adminWorkspace, null),
          "A test user must not reach a workspace created by the administrator.");
      String firstWorkspace = first.createWorkspace("JUnit test-user-1 " + UUID.randomUUID());
      assertEquals(200, first.apiStatus("GET", "/api/documents", firstWorkspace, null),
          "A test user must reach a workspace it created.");

      if (!admin.hasAccount("KEYCLOAK_TEST_USER_2_USERNAME", "KEYCLOAK_TEST_USER_2_PASSWORD")) {
        return;
      }
      try (RagEvaluationSession second = RagEvaluationSession.openAs(
          "KEYCLOAK_TEST_USER_2_USERNAME", "KEYCLOAK_TEST_USER_2_PASSWORD")) {
        assertBrowserLoginLifecycle(admin, "KEYCLOAK_TEST_USER_2_USERNAME", "KEYCLOAK_TEST_USER_2_PASSWORD", false);
        String secondSubject = assertOrdinaryUser(second, admin);
        assertFalse(firstSubject.equals(secondSubject), "The two test users must be different accounts.");
        assertEquals(403, second.apiStatus("GET", "/api/documents", firstWorkspace, null),
            "The second test user must not reach the first test user's workspace.");
        for (JsonNode workspace : second.api("GET", "/api/workspaces", null, null, null)) {
          assertFalse(firstWorkspace.equals(workspace.path("id").asText()),
              "The first test user's workspace must not be listed for the second.");
        }
      }
    }
  }

  /**
   * Checks that an anonymous visitor is offered GitHub on the Keycloak login page and that choosing
   * it hands over to GitHub with the configured OAuth app and callback URL. It stops before GitHub's
   * own sign-in, so no GitHub account is needed.
   */
  static void runGithubLoginEvaluation(RagEvaluationSession session) {
    String clientId = session.setting("KEYCLOAK_GITHUB_CLIENT_ID", "");
    assertFalse(clientId.isBlank(),
        "Set KEYCLOAK_GITHUB_CLIENT_ID and KEYCLOAK_GITHUB_CLIENT_SECRET in the ignored .env file and redeploy.");
    String keycloakUrl = session.setting("KEYCLOAK_PUBLIC_URL", "https://auth.localhost");
    try (var anonymous = session.newAnonymousContext()) {
      var page = anonymous.newPage();
      page.navigate(session.baseUrl() + "/");
      page.locator("#login-link").click();
      Locator github = page.locator("#social-github");
      github.waitFor(new Locator.WaitForOptions().setTimeout(30_000));
      String brokerLink = github.getAttribute("href");
      assertNotNull(brokerLink, "The GitHub button must link to the Keycloak broker.");
      var handover = anonymous.request().get(
          session.throughApplicationPort(java.net.URI.create(page.url()).resolve(brokerLink).toString()),
          com.microsoft.playwright.options.RequestOptions.create().setMaxRedirects(0));
      assertTrue(handover.status() >= 300 && handover.status() < 400,
          "Choosing GitHub must redirect, but returned HTTP " + handover.status() + ".");
      String target = handover.headers().get("location");
      assertNotNull(target, "The GitHub handover must name a redirect target.");
      assertTrue(target.startsWith("https://github.com/login/oauth/authorize?"),
          "The handover must go to GitHub's authorization page.");
      Map<String, String> query = new java.util.HashMap<>();
      for (String pair : java.net.URI.create(target).getRawQuery().split("&")) {
        int separator = pair.indexOf('=');
        query.put(pair.substring(0, separator),
            java.net.URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
      }
      assertEquals(clientId, query.get("client_id"), "GitHub must receive the configured OAuth app.");
      assertEquals(keycloakUrl + "/realms/rag/broker/github/endpoint", query.get("redirect_uri"),
          "The callback must be the URL registered in the GitHub OAuth app.");
      assertFalse(query.getOrDefault("state", "").isBlank(), "The handover must carry a state value.");
    }
  }

  private static void assertBrowserLoginLifecycle(
      RagEvaluationSession settings, String usernameKey, String passwordKey, boolean administrator) {
    try (var context = settings.newAnonymousContext()) {
      Page page = context.newPage();
      // The public application shell loads before sign-in; its API remains protected.
      page.navigate(settings.baseUrl() + "/");
      page.locator("#login-link").waitFor();
      assertTrue(page.locator("#login-link").isVisible(), "Signed-out visitors must be offered sign-in.");
      assertEquals(401, context.request().get(settings.baseUrl() + "/api/me").status(),
          "Anonymous browser must not access the account API");
      page.locator("#login-link").click();
      page.locator("input[name='username']").waitFor();
      assertEquals(0, page.locator("#kc-registration").count(),
          "Local self-registration must not be offered.");
      page.locator("input[name='username']").fill(settings.setting(usernameKey, ""));
      page.locator("input[name='password']").fill("invalid-synthetic-password-" + UUID.randomUUID());
      page.locator("button[type='submit'], input[type='submit']").first().click();
      page.getByText("Invalid username or password.").first().waitFor();
      page.locator("input[name='password']").fill(settings.setting(passwordKey, ""));
      page.locator("button[type='submit'], input[type='submit']").first().click();
      page.waitForURL(url -> java.net.URI.create(url).getHost().equalsIgnoreCase(
          java.net.URI.create(settings.baseUrl()).getHost()));
      @SuppressWarnings("unchecked")
      Map<String, Object> me = (Map<String, Object>) page.evaluate("async () => (await fetch('/api/me')).json()");
      assertTrue(((List<?>) me.get("authorities")).contains(administrator ? "ROLE_ADMIN" : "ROLE_USER"));
      if (!administrator) assertFalse(((List<?>) me.get("authorities")).contains("ROLE_ADMIN"));
      assertEquals(403, page.evaluate("""
          async () => (await fetch('/api/workspaces', {method:'POST',
            headers:{'Content-Type':'application/json'},body:JSON.stringify({name:'csrf must reject'})})).status
          """), "A signed-in browser still requires CSRF for mutations");
      page.navigate(settings.baseUrl() + "/files");
      page.locator("#workspace-select:not([disabled])").waitFor();
      page.reload();
      page.locator("#workspace-select:not([disabled])").waitFor();
      page.navigate(settings.baseUrl() + "/");
      page.locator("#logout-button").waitFor();
      page.locator("#logout-button").click();
      page.locator("#login-link").waitFor();
      assertEquals(401, page.evaluate("async () => (await fetch('/api/me')).status"),
          "Logout must invalidate the application session");
      page.navigate(settings.baseUrl() + "/");
      page.locator("#login-link").click();
      page.locator("input[name='username']").waitFor(
          new Locator.WaitForOptions().setTimeout(15_000));
    }
  }

  /** Returns the account's subject after checking its roles and personal workspace. */
  private static String assertOrdinaryUser(RagEvaluationSession user, RagEvaluationSession admin) {
    JsonNode me = user.api("GET", "/api/me", null, null, null);
    String subject = me.path("subject").asText();
    assertFalse(subject.isBlank(), "A signed-in test user must have a subject.");
    assertFalse(subject.equals(admin.api("GET", "/api/me", null, null, null).path("subject").asText()),
        "A test user must not be the administrator account.");
    List<String> roles = authorities(user);
    assertTrue(roles.contains("ROLE_USER"), "A test user must hold the USER role, but has " + roles);
    assertFalse(roles.contains("ROLE_ADMIN"), "A test user must not hold the ADMIN role.");
    boolean ownsWorkspace = false;
    for (JsonNode workspace : user.api("GET", "/api/workspaces", null, null, null)) {
      ownsWorkspace |= "OWNER".equals(workspace.path("role").asText());
    }
    assertTrue(ownsWorkspace, "A test user must own a personal workspace.");
    return subject;
  }

  private static List<String> authorities(RagEvaluationSession session) {
    List<String> result = new ArrayList<>();
    session.api("GET", "/api/me", null, null, null).path("authorities").forEach(role -> result.add(role.asText()));
    return result;
  }
}
