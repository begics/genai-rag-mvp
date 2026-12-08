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

/** Sign-in and access suites for the Keycloak and GitHub accounts. */
final class AccountEvaluation {
  private AccountEvaluation() {}

  /**
   * Checks full administrator access and the limited access of any configured test accounts.
   */
  static void runTestUsersEvaluation(RagEvaluationSession admin) {
    assertFalse(admin.api("GET", "/api/me", null, null, null).path("subject").asText().isBlank(),
        "The administrator access token must carry a subject.");
    assertEquals(200, admin.apiStatus("GET", "/api/workspaces", null, null),
        "The administrator must be able to load workspaces after signing in.");
    assertTrue(authorities(admin).contains("ROLE_ADMIN"), "The administrator must hold the ADMIN role.");
    assertTrue(authorities(admin).contains("ROLE_FULL_ACCESS"), "The administrator must have full access.");
    assertBrowserLoginLifecycle(admin, "KEYCLOAK_ADMIN_USERNAME", "KEYCLOAK_ADMIN_PASSWORD", true);
    for (int number : List.of(1, 2)) {
      String username = "KEYCLOAK_TEST_USER_" + number + "_USERNAME";
      String password = "KEYCLOAK_TEST_USER_" + number + "_PASSWORD";
      if (admin.hasAccount(username, password)) {
        assertBrowserLoginLifecycle(admin, username, password, false);
        try (RagEvaluationSession user = RagEvaluationSession.openAs(username, password)) {
          assertOrdinaryUser(user, admin);
          assertEquals(200, user.apiStatus("GET", "/api/workspaces", null, null));
          assertEquals(200, user.apiStatus("GET", "/api/documents", null, null));
          assertEquals(403, user.apiStatus("GET", "/api/ops/metrics", null, null));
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
      List<String> apiResponses = new ArrayList<>();
      page.onResponse(response -> {
        if (response.url().contains("/api/")) {
          apiResponses.add(response.request().method() + " " + response.status() + " "
              + java.net.URI.create(response.url()).getPath());
        }
      });
      page.navigate(settings.baseUrl() + "/");
      page.locator("input[name='username']").waitFor();
      assertEquals(401, context.request().get(settings.baseUrl() + "/api/me").status(),
          "Anonymous browser must not access the account API");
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
      try {
        page.locator("#question:not([disabled]):visible, #preparation-panel:visible").first().waitFor(
            new Locator.WaitForOptions().setTimeout(10_000));
      } catch (com.microsoft.playwright.TimeoutError error) {
        throw new AssertionError("The Assistant did not finish loading after login. URL: "
            + page.url() + "; status: " + page.locator("#chat-status").textContent()
            + "; model status: " + page.locator("#current-model-status").textContent()
            + "; API responses: " + apiResponses, error);
      }
      page.locator("#workspace-select:not([disabled])").waitFor();
      if (administrator) {
        page.navigate(settings.baseUrl() + "/files");
        page.locator("#workspace-select:not([disabled])").waitFor();
        page.reload();
        page.locator("#workspace-select:not([disabled])").waitFor();
      } else {
        for (String path : List.of("/files", "/ops", "/files.html", "/ops.html")) {
          assertEquals(403, context.request().get(settings.baseUrl() + path).status(),
              "Limited accounts must not access " + path);
        }
      }
      String parallelUrl = settings.parallelFrontendUrl();
      page.navigate(parallelUrl + "/");
      page.locator("#workspace-select:not([disabled])").waitFor();
      @SuppressWarnings("unchecked")
      Map<String, Object> parallelMe = (Map<String, Object>) page.evaluate(
          "async () => (await fetch('/api/me')).json()");
      assertSameBrowserSubject(me, parallelMe);
      assertTrue(((List<?>) parallelMe.get("authorities")).contains(administrator ? "ROLE_ADMIN" : "ROLE_USER"),
          "The parallel frontend must reuse the signed-in account.");
      if (!administrator) {
        for (String path : List.of("/files", "/ops", "/files.html", "/ops.html")) {
          assertEquals(403, context.request().get(parallelUrl + path).status(),
              "Limited accounts must not access the parallel frontend " + path);
        }
      }
      page.locator("#logout-button").waitFor();
      page.locator("#logout-button").click();
      page.locator("input[name='username']").waitFor();
      assertEquals(401, context.request().get(settings.baseUrl() + "/api/me").status(),
          "Logout from the parallel frontend must invalidate the legacy frontend session");
      assertEquals(401, context.request().get(parallelUrl + "/api/me").status(),
          "Logout must invalidate the parallel frontend session");
      page.navigate(settings.baseUrl() + "/");
      page.locator("input[name='username']").waitFor(
          new Locator.WaitForOptions().setTimeout(15_000));
    }
  }

  static void assertSameBrowserSubject(Map<String, Object> primary, Map<String, Object> parallel) {
    String primarySubject = browserSubject(primary, "legacy frontend");
    String parallelSubject = browserSubject(parallel, "parallel frontend");
    assertEquals(primarySubject, parallelSubject,
        "Both frontend origins must report the same signed-in subject.");
  }

  private static String browserSubject(Map<String, Object> account, String frontend) {
    Object subject = account.get("subject");
    assertTrue(subject instanceof String && !((String) subject).isBlank(),
        "The " + frontend + " must report a nonblank browser subject.");
    return (String) subject;
  }

  private static void assertOrdinaryUser(RagEvaluationSession user, RagEvaluationSession admin) {
    JsonNode me = user.api("GET", "/api/me", null, null, null);
    String subject = me.path("subject").asText();
    assertFalse(subject.isBlank(), "A signed-in test user must have a subject.");
    assertFalse(subject.equals(admin.api("GET", "/api/me", null, null, null).path("subject").asText()),
        "A test user must not be the administrator account.");
    List<String> roles = authorities(user);
    assertTrue(roles.contains("ROLE_USER"), "A test user must hold the USER role, but has " + roles);
    assertFalse(roles.contains("ROLE_ADMIN"), "A test user must not hold the ADMIN role.");
    assertFalse(roles.contains("ROLE_FULL_ACCESS"), "A test user must not have full access.");
  }

  private static List<String> authorities(RagEvaluationSession session) {
    List<String> result = new ArrayList<>();
    session.api("GET", "/api/me", null, null, null).path("authorities").forEach(role -> result.add(role.asText()));
    return result;
  }
}
