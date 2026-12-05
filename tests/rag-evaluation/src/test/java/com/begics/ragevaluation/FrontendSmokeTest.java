package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Loads the static frontend in a headless browser against a stubbed same-origin backend. Pages are
 * served with the response headers from the Nginx configuration, so a script or style blocked by
 * the deployed Content-Security-Policy fails these tests. No application, provider, or network
 * service is contacted.
 */
@Tag("frontend")
class FrontendSmokeTest {
  private static final String WORKSPACE_ID = "11111111-2222-3333-4444-555555555555";
  private static final String UPLOADS = "uploads/" + WORKSPACE_ID + "/";
  private static final String CSRF_TOKEN = "csrf-smoke-token";
  private static final Pattern NGINX_HEADER =
      Pattern.compile("^\\s*add_header\\s+(\\S+)\\s+(?:\"([^\"]*)\"|(\\S+))\\s+always;\\s*$");
  private static final Map<String, String> CONTENT_TYPES = Map.of(
      "html", "text/html; charset=utf-8",
      "js", "text/javascript; charset=utf-8",
      "css", "text/css; charset=utf-8",
      "svg", "image/svg+xml",
      "png", "image/png",
      "ico", "image/x-icon",
      "webmanifest", "application/manifest+json");

  private static Path publicDirectory;
  private static Map<String, String> securityHeaders;
  private static HttpServer server;
  private static String baseUrl;
  private static Playwright playwright;
  private static Browser browser;
  private static volatile boolean signedIn;
  private static volatile String documentStatistics;
  private static final List<ApiCall> apiCalls = new CopyOnWriteArrayList<>();

  private final List<String> browserErrors = new CopyOnWriteArrayList<>();
  private BrowserContext context;
  private Page page;

  private record ApiCall(String method, String path, Map<String, String> headers, String body) {}

  @Test
  void profiledRequestMeasuresFinalResponseAndHonorsExplicitTimeout() throws IOException {
    page.navigate(baseUrl + "/");
    String response = (String) page.evaluate(RagEvaluationSession.REQUEST_SCRIPT,
        Map.of("method", "POST", "path", "/api/query/stream", "workspaceId", WORKSPACE_ID,
            "payload", Map.of("question", "Fixture question"), "profileStream", true, "timeoutMillis", 1000));
    var profile = new ObjectMapper().readTree(response);
    assertEquals(200, profile.path("status").asInt());
    assertTrue(profile.path("elapsedMillis").asDouble() >= 0);
    assertEquals("The maintenance window starts on Sunday at 02:00.",
        ModelComparisonEvaluation.streamResult(profile.path("text").asText()).path("answer").asText());
    page.evaluate("""
        () => {
          const original = window.fetch;
          window.fetch = (url, options) => url === '/api/stall'
            ? new Promise((resolve, reject) => options.signal.addEventListener('abort',
                () => reject(options.signal.reason), {once:true}))
            : original(url, options);
        }
        """);
    org.junit.jupiter.api.Assertions.assertThrows(com.microsoft.playwright.PlaywrightException.class, () ->
        page.evaluate(RagEvaluationSession.REQUEST_SCRIPT,
            Map.of("method", "POST", "path", "/api/stall", "payload", Map.of(),
                "profileStream", true, "timeoutMillis", 50)));
  }

  @Test
  void displaysSafeErrorReferenceAndDoesNotConfirmMalformedSuccessfulResponses() {
    page.route("**/api/models", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(503)
            .setContentType("application/problem+json")
            .setBody("{\"detail\":\"A required service is unavailable.\",\"errorId\":\"error-123\"}")));
    page.navigate(baseUrl + "/");
    assertThat(page.locator("#model-selection-status")).containsText("Error reference: error-123");
    page.unroute("**/api/models");
    page.route("**/api/models", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(200).setBody("not-json")));
    page.reload();
    assertThat(page.locator("#model-selection-status")).containsText("invalid response");
    browserErrors.removeIf(error -> error.equals("HTTP 503: " + baseUrl + "/api/models")
        || error.equals("console error: Failed to load resource: the server responded with a status of 503 (Service Unavailable)"));
  }

  @Test
  void stopsStalledScreeningBatchAndCancelsOnlyAttemptedFiles() {
    page.route("**/api/indexing-jobs", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[" + QUEUED_JOB + "]")));
    List<String> cancelled = new CopyOnWriteArrayList<>();
    page.route("**/api/indexing-jobs/*/cancel", route -> {
      cancelled.add(route.request().url());
      assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
          .setBody(QUEUED_JOB.replace("\"QUEUED\"", "\"CANCELLED\"")));
    });
    page.navigate(baseUrl + "/files");
    page.locator("#search-input").fill("notes");
    page.locator("#select-all").check();
    // The first enqueue is still awaiting a response, but the server has created its job.
    page.evaluate("""
        () => {
          const original = window.fetch;
          window.fetch = (url, options) => url === '/api/indexing-jobs/s3'
            ? new Promise((resolve, reject) => options.signal.addEventListener('abort',
                () => reject(new DOMException('Stopped', 'AbortError')), {once:true}))
            : original(url, options);
        }
        """);
    page.onDialog(dialog -> dialog.accept());
    page.locator("#bulk-index-button").click();
    page.locator("#bulk-stop-button").click();
    assertThat(page.locator("#page-status")).containsText("1 jobs cancelled");
    assertEquals(1, cancelled.size());
    assertThat(page.locator("#workspace-select")).isEnabled();
    assertThat(page.locator("#selected-count")).hasText("1 selected");
    assertThat(page.locator("#file-rows")).containsText("Stopped");
  }

  @Test
  void stopsApprovalBatchWithoutCancellingUnattemptedReview() {
    String first = "aaaaaaaa-0000-0000-0000-000000000001";
    String second = "aaaaaaaa-0000-0000-0000-000000000003";
    page.route("**/api/indexing-jobs", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[" + REVIEW_JOB + ","
                + REVIEW_JOB.replace(first, second).replace("contract.docx", "notes.txt") + "]")));
    List<String> cancelled = new CopyOnWriteArrayList<>();
    page.route("**/api/indexing-jobs/*/cancel", route -> {
      cancelled.add(route.request().url());
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
          .setBody(REVIEW_JOB.replace("\"AWAITING_APPROVAL\"", "\"CANCELLED\"")
              .replace("\"REVIEW_PENDING\"", "\"CANCELLED\"")));
    });
    page.navigate(baseUrl + "/files");
    page.locator("#select-all").check();
    page.locator("#bulk-approve-button").click();
    page.locator("#bulk-review-confirmation").check();
    page.evaluate("""
        () => {
          const original = window.fetch;
          window.fetch = (url, options) => url.endsWith('/approve')
            ? new Promise((resolve, reject) => options.signal.addEventListener('abort',
                () => reject(new DOMException('Stopped', 'AbortError')), {once:true}))
            : original(url, options);
        }
        """);
    page.locator("#bulk-review-submit").click();
    page.locator("#bulk-stop-button").click();
    assertThat(page.locator("#page-status")).containsText("1 jobs cancelled");
    assertEquals(1, cancelled.size());
    assertTrue(cancelled.getFirst().contains(first));
    assertThat(page.locator("#workspace-select")).isEnabled();
    assertThat(page.locator("#selected-count")).hasText("3 selected");
  }

  @Test
  void logoutNavigatesToIdentityProviderWithCsrfProtectedPost() {
    page.route("**/logout", route -> {
      assertEquals("POST", route.request().method());
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      assertEquals("application/json", route.request().headers().get("accept"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(204)
          .setHeaders(Map.of("X-Logout-Location", "https://identity.example/signed-out")));
    });
    page.route("https://identity.example/signed-out", route -> {
      assertTrue(route.request().isNavigationRequest());
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setContentType("text/html").setBody("<html><body>Signed out</body></html>"));
    });
    page.navigate(baseUrl + "/");
    page.locator("#logout-button").click();
    page.waitForURL("https://identity.example/signed-out");
  }

  @Test
  void logoutMissingDestinationReportsFailureInsteadOfClaimingSuccess() {
    page.route("**/logout", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(204)));
    page.navigate(baseUrl + "/");
    page.locator("#logout-button").click();
    assertThat(page.locator("#chat-status")).containsText("Logout failed:");
    assertEquals(baseUrl + "/", page.url());
  }

  @Test
  void selectsVisibleFilesAndScreensOnlyEligibleSelections() {
    page.navigate(baseUrl + "/files");
    assertThat(page.locator("#select-all")).isVisible();
    page.locator("#search-input").fill("notes");
    page.locator("#select-all").check();
    assertThat(page.locator("#selected-count")).hasText("1 selected");
    page.onDialog(dialog -> dialog.accept());
    page.locator("#bulk-index-button").click();
    assertThat(page.locator("#page-status")).containsText("1 file submitted for screening");
    List<ApiCall> submissions = apiCalls.stream()
        .filter(call -> call.path().equals("/api/indexing-jobs/s3") && call.method().equals("POST")).toList();
    assertEquals(1, submissions.size());
    assertTrue(submissions.getFirst().body().contains("notes.txt"));
    assertEquals(WORKSPACE_ID, submissions.getFirst().headers().get("x-workspace-id"));
    assertEquals(CSRF_TOKEN, submissions.getFirst().headers().get("x-xsrf-token"));
  }

  @Test
  void bulkApprovalRequiresReviewAndReportsPartialFailures() {
    String first = "aaaaaaaa-0000-0000-0000-000000000001";
    String second = "aaaaaaaa-0000-0000-0000-000000000003";
    List<String> approvals = new CopyOnWriteArrayList<>();
    page.route("**/api/indexing-jobs", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("[" + REVIEW_JOB + ","
            + REVIEW_JOB.replace(first, second).replace("contract.docx", "notes.txt") + "]")));
    page.route("**/api/indexing-jobs/*/approve", route -> {
      approvals.add(route.request().url());
      assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      boolean fail = route.request().url().contains(second);
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(fail ? 409 : 200)
          .setContentType("application/json").setBody(fail ? "{\"detail\":\"Already reviewed\"}" : "{}"));
    });
    page.navigate(baseUrl + "/files");
    page.locator("#select-all").check();
    page.locator("#bulk-approve-button").click();
    assertThat(page.locator("#bulk-review-results")).containsText("2 ready for approval; 1 selected files skipped");
    assertThat(page.locator("#bulk-review-submit")).isDisabled();
    page.locator("#bulk-review-cancel").click();
    assertTrue(approvals.isEmpty());
    page.locator("#bulk-approve-button").click();
    page.locator("#bulk-review-confirmation").check();
    page.locator("#bulk-review-submit").click();
    assertThat(page.locator("#page-status")).containsText("1 approved for indexing; 1 failed");
    assertThat(page.locator("#page-status")).containsText("Already reviewed");
    assertThat(page.locator("#page-status")).hasClass("page-status error");
    assertThat(page.locator("#selected-count")).hasText("2 selected");
    assertThat(page.locator("#workspace-select")).isEnabled();
    assertEquals(2, approvals.size());
    assertTrue(browserErrors.stream().anyMatch(error -> error.contains("409")));
    browserErrors.removeIf(error -> error.equals("HTTP 409: " + baseUrl
        + "/api/indexing-jobs/" + second + "/approve")
        || error.equals("console error: Failed to load resource: the server responded with a status of 409 (Conflict)"));
  }

  @Test
  void unreadableScreeningCannotBeBulkApproved() {
    page.route("**/api/indexing-jobs", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("[" + REVIEW_JOB.replace("\"[]\"", "\"invalid-json\"") + "]")));
    page.navigate(baseUrl + "/files");
    page.locator("#select-all").check();
    assertThat(page.locator("#bulk-approve-button")).isDisabled();
  }

  @BeforeAll
  static void serveFrontendAndStartBrowser() throws IOException {
    Path frontend = RagEvaluationSession.findRepositoryRoot(Path.of(System.getProperty("user.dir")))
        .resolve("frontend-service");
    publicDirectory = frontend.resolve("public").toRealPath();
    securityHeaders = readSecurityHeaders(frontend.resolve("nginx/security-headers.conf"));
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", FrontendSmokeTest::handle);
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    playwright = Playwright.create();
    browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
  }

  @AfterAll
  static void stopBrowserAndServer() {
    if (browser != null) browser.close();
    if (playwright != null) playwright.close();
    if (server != null) server.stop(0);
  }

  @BeforeEach
  void openPage() {
    signedIn = true;
    documentStatistics = """
        {"available":true,"characters":100,"letters":80,"words":15,
         "physicalPages":4,"detectedPictures":0,"detectedTables":null,"slideCount":3}
        """;
    apiCalls.clear();
    context = browser.newContext();
    page = context.newPage();
    page.onPageError(error -> browserErrors.add("page error: " + error));
    page.onConsoleMessage(message -> {
      // Chromium logs every non-2xx fetch; the 401 of an anonymous visitor is expected behavior.
      if ("error".equals(message.type()) && !message.text().contains("status of 401")) {
        browserErrors.add("console error: " + message.text());
      }
    });
    page.onRequestFailed(request -> browserErrors.add("request failed: " + request.url()));
    page.onResponse(response -> {
      if (response.status() >= 400 && response.status() != 401) {
        browserErrors.add("HTTP " + response.status() + ": " + response.url());
      }
    });
  }

  @AfterEach
  void closePageWithoutBrowserErrors() {
    context.close();
    assertEquals(List.of(), browserErrors,
        "The page reported script, Content-Security-Policy, or loading errors");
  }

  @Test
  void invalidModelCatalogDisablesBothSelectorsAndReportsTheFailure() {
    page.route("**/api/models", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions()
            .setContentType("application/json")
            .setBody("""
                {"chatModels":["answer-alternative"],"defaultChatModel":"answer-default",
                 "plannerModels":"invalid","defaultPlannerModel":"planner-default"}
                """)));
    page.navigate(baseUrl + "/");
    page.locator("details.advanced-settings summary").click();
    assertThat(page.locator("#model-selection-status")).containsText("Model selection unavailable");
    assertThat(page.locator("#chat-model")).isDisabled();
    assertThat(page.locator("#planner-model")).isDisabled();
    page.locator("#agentic-enabled").uncheck();
    page.locator("#agentic-enabled").check();
    assertThat(page.locator("#planner-model")).isDisabled();
  }

  @Test
  void servesPagesWithTheNginxSecurityHeaders() {
    var response = page.navigate(baseUrl + "/demo.html");

    assertEquals(200, response.status());
    assertTrue(response.headerValue("content-security-policy").contains("default-src 'self'"));
    assertEquals("nosniff", response.headerValue("x-content-type-options"));
    assertEquals("DENY", response.headerValue("x-frame-options"));
  }

  @Test
  void opsGuideExplainsActualPracticesAndBoundariesOnBothPagesWithoutJavascript() {
    try (BrowserContext staticContext = browser.newContext(
        new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
      Page staticPage = staticContext.newPage();
      for (String path : List.of("/", "/demo.html")) {
        staticPage.navigate(baseUrl + path);
        var guide = staticPage.locator("#ops-guide");
        assertThat(guide).isVisible();
        assertThat(guide.locator("h2")).hasText("DevOps, MLOps & LLMOps in this app");
        assertThat(guide.locator(".ops-guide-card")).hasCount(3);
        assertThat(guide).containsText("not a live status dashboard");
        assertThat(guide).containsText("GitHub Actions");
        assertThat(guide).containsText("Flyway");
        assertThat(guide).containsText("golden sets");
        assertThat(guide).containsText("estimated CHF");
        assertThat(guide).containsText("no training pipeline");
        assertThat(guide).containsText("Unknown cost");
        for (String source : List.of("PostgreSQL 17", "NIST", "SQLite", "OpenAlex")) {
          assertThat(guide).containsText(source);
        }
        assertThat(guide).containsText("require review");
        guide.locator("summary").click();
        assertThat(guide.locator("ol li")).hasCount(4);
        assertThat(guide.locator("ol")).isVisible();
        staticPage.setViewportSize(375, 812);
        assertEquals(1, ((Number) staticPage.evaluate("""
            () => {
              const cards = [...document.querySelectorAll('.ops-guide-card')];
              return new Set(cards.map(card => Math.round(card.getBoundingClientRect().x))).size;
            }
            """)).intValue(), "Ops cards must stack on mobile");
        assertTrue((Boolean) staticPage.evaluate("""
            () => [...document.querySelectorAll('#ops-guide, #ops-guide *')].every(element =>
              element.getBoundingClientRect().right <= innerWidth)
            """), "Ops guide must not overflow a mobile viewport");
        staticPage.setViewportSize(1280, 720);
      }
      assertEquals(List.of(), apiCalls, "Static Ops explanations must not call the backend");
    }
  }

  @Test
  void demoShowsTheThreeRagStagesAndAnswersFromPreparedSamplesOnly() {
    page.navigate(baseUrl + "/demo.html");

    assertThat(page.locator(".rag-stages li")).hasCount(3);
    assertThat(page.locator(".rag-stages li small")).hasText(new String[] {
        "rag-service · preparation", "rag-service · retrieval", "rag-service · generation"});
    assertThat(page.locator("#answer")).isHidden();

    page.locator("button[data-question]").first().click();

    assertThat(page.locator("#answer")).isVisible();
    assertThat(page.locator("#answer-text")).containsText("reviewed by a subject-matter expert");
    assertThat(page.locator("#source-list li")).hasText(new String[] {"Responsible AI guide · passage 2"});
    assertThat(page.locator("#demo-status")).containsText("no AI provider was contacted");

    page.locator("#question-input").fill("What is the weather in Zurich?");
    page.locator("#question-form button[type=submit]").click();

    assertThat(page.locator("#answer-text")).containsText("do not contain a prepared answer");
    assertThat(page.locator("#source-list li")).hasText(new String[] {"No supporting sample passage found"});
    assertEquals(List.of(), apiCalls, "The public demo must not call the backend");
  }

  @Test
  void filesLibraryAsksAnonymousVisitorsToSignIn() {
    signedIn = false;

    page.navigate(baseUrl + "/files");

    assertThat(page.locator("#action-heading")).hasText("Your library is private");
    assertThat(page.locator("#sign-in-link")).isVisible();
    assertThat(page.locator("#sign-in-link")).hasAttribute("href", "/files/sign-in");
    assertThat(page.locator("#upload-button")).isDisabled();
    assertThat(page.locator("#file-rows")).containsText("Sign in to view workspace files.");
    assertThat(page.locator("#total-count")).hasText("—");
  }

  @Test
  void filesLibraryListsWorkspaceFilesFiltersThemAndSubmitsOneForScreening() {
    page.navigate(baseUrl + "/files");

    assertThat(page.locator("#page-status")).hasText("3 files in this workspace.");
    assertThat(page.locator("#workspace-select")).hasValue(WORKSPACE_ID);
    assertThat(page.locator("#total-count")).hasText("3");
    assertThat(page.locator("#approval-count")).hasText("1");
    assertThat(page.locator("#indexed-count")).hasText("1");
    assertThat(page.locator("#file-rows .status-badge")).hasText(new String[] {
        "Searchable", "Needs review", "Uploaded"});
    assertThat(page.locator("#file-rows tr").first()).containsText("4 searchable chunks");
    assertThat(page.locator("#action-panel")).isHidden();

    page.locator("#search-input").fill("notes");

    assertThat(page.locator("#visible-count")).hasText("1 of 3 files");
    assertThat(page.locator("#file-rows .file-name")).hasText(new String[] {"notes.txt"});

    page.locator("#file-rows tr").first()
        .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Screen").setExact(true))
        .click();

    assertThat(page.locator("#page-status")).hasText("3 files in this workspace.");
    ApiCall submission = singleCall("POST", "/api/indexing-jobs/s3");
    assertEquals(CSRF_TOKEN, submission.headers().get("x-xsrf-token"));
    assertEquals(WORKSPACE_ID, submission.headers().get("x-workspace-id"));
    assertNotNull(submission.headers().get("idempotency-key"));
    assertEquals("{\"key\":\"" + UPLOADS + "notes.txt\"}", submission.body());
  }

  @Test
  void filesLibraryShowsDocumentStatisticsAndUnknownDetections() {
    page.navigate(baseUrl + "/files");
    page.locator("#file-rows tr").first()
        .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details").setExact(true))
        .click();
    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new Page.GetByRoleOptions().setName("Load document statistics")).click();

    assertThat(page.locator("#detail-content [role=status]")).containsText("15 words");
    assertThat(page.locator("#detail-content [role=status]")).containsText("PDF pages reported by converter: 4");
    assertThat(page.locator("#detail-content [role=status]"))
        .containsText("Presentation slides reported by converter: 3");
    assertThat(page.locator("#detail-content [role=status]")).containsText("Detected pictures: 0");
    assertThat(page.locator("#detail-content [role=status]")).containsText("Detected tables: unknown");
    assertEquals(WORKSPACE_ID, singleCall("GET", "/api/documents/doc-1/statistics").headers().get("x-workspace-id"));
  }

  @Test
  void filesLibraryDistinguishesUnavailableTextFromAvailableLayout() {
    documentStatistics = """
        {"available":false,"characters":null,"letters":null,"words":null,
         "physicalPages":null,"detectedPictures":null,"detectedTables":null,"slideCount":2}
        """;
    page.navigate(baseUrl + "/files");
    page.locator("#file-rows tr").first()
        .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details").setExact(true))
        .click();
    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new Page.GetByRoleOptions().setName("Load document statistics")).click();

    assertThat(page.locator("#detail-content [role=status]")).containsText("Text counts are unavailable");
    assertThat(page.locator("#detail-content [role=status]"))
        .containsText("Presentation slides reported by converter: 2");
  }

  @Test
  void assistantAndFilesAreInstallableButTheDemoIsNot() throws IOException {
    for (String path : List.of("/", "/files")) {
      // Let each page finish its API calls so the next navigation does not abort them.
      page.navigate(baseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      assertThat(page.locator("link[rel=manifest]")).hasAttribute("href", "/manifest.webmanifest");
    }
    var manifestResponse = page.request().get(baseUrl + "/manifest.webmanifest");
    assertEquals(200, manifestResponse.status());
    var manifest = new ObjectMapper().readTree(manifestResponse.body());
    assertEquals("RAG Assistant", manifest.get("name").asText());
    assertEquals("/", manifest.get("start_url").asText());
    assertEquals("/", manifest.get("scope").asText());
    assertEquals("standalone", manifest.get("display").asText());
    List<String> iconSizes = new java.util.ArrayList<>();
    for (var icon : manifest.get("icons")) {
      assertEquals(200, page.request().get(baseUrl + icon.get("src").asText()).status(), icon.toString());
      iconSizes.add(icon.get("sizes").asText() + " " + icon.get("purpose").asText());
    }
    assertTrue(iconSizes.containsAll(List.of("192x192 any", "512x512 any", "512x512 maskable")), iconSizes.toString());

    page.navigate(baseUrl + "/demo.html");
    assertEquals(0, page.locator("link[rel=manifest]").count());
  }

  @Test
  void serviceWorkerCacheVersionIsLeftForTheImageBuildToStamp() throws IOException {
    String source = Files.readString(publicDirectory.resolve("sw.js"));

    assertEquals(1, source.split("'__BUILD_ID__'", -1).length - 1,
        "the frontend Dockerfile replaces exactly one quoted __BUILD_ID__ placeholder");
  }

  @Test
  void serviceWorkerServesTheAppShellOfflineAndNeverStoresApiResponses() {
    page.navigate(baseUrl + "/files");
    page.evaluate("""
        async () => {
          await navigator.serviceWorker.ready;
          if (!navigator.serviceWorker.controller) {
            await new Promise(resolve =>
                navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true }));
          }
        }""");
    page.reload();
    assertThat(page.locator("#file-list, main").first()).isVisible();
    @SuppressWarnings("unchecked")
    List<String> cached = (List<String>) page.evaluate("""
        async () => {
          const urls = [];
          for (const name of await caches.keys()) {
            for (const request of await (await caches.open(name)).keys()) {
              urls.push(new URL(request.url).pathname);
            }
          }
          return urls;
        }""");
    assertTrue(cached.containsAll(List.of("/", "/files", "/offline.html", "/files.js", "/ops-guide.css")), cached.toString());
    assertTrue(cached.stream().noneMatch(path -> path.startsWith("/api/")), cached.toString());

    context.setOffline(true);
    try {
      page.navigate(baseUrl + "/files");
      assertEquals("Files · RAG Assistant", page.title());
      assertThat(page.locator("#pwa-banner")).containsText("You are offline");
      page.navigate(baseUrl + "/demo.html");
      assertThat(page.locator("h1")).hasText("You are offline");
    } finally {
      context.setOffline(false);
    }
    // Offline API calls and resource loads fail by design; only the assertions above matter here.
    browserErrors.clear();
  }

  @Test
  void assistantDisablesTheChatForAnonymousVisitors() {
    signedIn = false;

    page.navigate(baseUrl + "/");

    assertThat(page.locator("#login-link")).isVisible();
    assertThat(page.locator("#question")).isDisabled();
    assertThat(page.locator("#ask-button")).isDisabled();
    assertThat(page.locator("#account-name")).isEmpty();
  }

  @Test
  void assistantSubmitsSelectedModelsAndDisablesPlannerForDirectQuestions() throws IOException {
    page.navigate(baseUrl + "/");
    page.locator("details.advanced-settings summary").click();
    assertThat(page.locator("#chat-model")).isEnabled();
    page.locator("#chat-model").selectOption("chat-alternative");
    page.locator("#planner-model").selectOption("planner-alternative");
    page.locator("#question").fill("Selected models?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-status")).containsText("Agent completed");
    var agentBody = new ObjectMapper().readTree(singleCall("POST", "/api/agent/query/stream").body());
    assertEquals("chat-alternative", agentBody.path("chatModel").asText());
    assertEquals("planner-alternative", agentBody.path("plannerModel").asText());
    page.locator("#agentic-enabled").uncheck();
    assertThat(page.locator("#planner-model")).isDisabled();
    page.locator("#question").fill("Direct models?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant")).hasCount(2);
    var directBody = new ObjectMapper().readTree(singleCall("POST", "/api/query/stream").body());
    assertEquals("chat-alternative", directBody.path("chatModel").asText());
    assertFalse(directBody.has("plannerModel"));
  }

  @Test
  void assistantLoadsTheWorkspaceAndAnswersThroughTheAgentByDefault() {
    page.navigate(baseUrl + "/");

    assertThat(page.locator("#account-name")).hasText("smoke-user");
    assertThat(page.locator("#login-link")).isHidden();
    assertThat(page.locator("#workspace-select")).hasValue(WORKSPACE_ID);
    assertThat(page.locator("[data-pipeline-model=provider]").first()).hasText("Offline demo mode");
    assertThat(page.locator("#agentic-enabled")).isChecked();

    page.locator("#question").fill("When does the maintenance window start?");
    page.locator("#ask-button").click();

    assertThat(page.locator("#chat-log .message.assistant .message-body"))
        .containsText("The maintenance window starts on Sunday at 02:00.");
    assertThat(page.locator("#chat-log .message.assistant .agent-trace summary"))
        .hasText("How this answer was found · 2 completed steps");
    assertThat(page.locator("#chat-log .message.assistant .model-provenance"))
        .containsText("Planner model: planner-effective");
    assertThat(page.locator("#chat-log .message.assistant .sources li")).containsText(
        new String[] {"handbook.pdf"});
    assertThat(page.locator("#chat-status")).containsText("Agent completed 2 trace steps");
    assertThat(page.locator("#chat-log")).not().containsText("Unverified draft text");
    assertThat(page.locator("#chat-log .draft-text")).hasCount(0);
    ApiCall query = singleCall("POST", "/api/agent/query/stream");
    assertEquals("text/event-stream, application/json", query.headers().get("accept"));
    assertEquals(CSRF_TOKEN, query.headers().get("x-xsrf-token"));
    assertEquals(WORKSPACE_ID, query.headers().get("x-workspace-id"));
    assertTrue(query.body().contains("\"question\":\"When does the maintenance window start?\""), query.body());
  }

  @Test
  void assistantAnswersADirectQuestionWithItsSourcesWhenTheAgentIsSwitchedOff() throws IOException {
    page.navigate(baseUrl + "/");
    assertThat(page.locator("#account-name")).hasText("smoke-user");

    page.locator("details.advanced-settings summary").click();
    page.locator("#agentic-enabled").uncheck();
    page.locator("#question").fill("When does the maintenance window start?");
    page.locator("#ask-button").click();

    assertThat(page.locator("#chat-log .message.user .message-body"))
        .hasText("When does the maintenance window start?");
    assertThat(page.locator("#chat-log .message.assistant .message-body"))
        .containsText("The maintenance window starts on Sunday at 02:00.");
    assertThat(page.locator("#chat-log .message.assistant .agent-trace")).hasCount(0);
    assertThat(page.locator("#chat-log .message.assistant .sources li")).containsText(
        new String[] {"handbook.pdf"});
    var provenance = page.locator("#chat-log .message.assistant .model-provenance");
    assertThat(provenance).containsText("Answer model: <img src=x onerror=alert(1)>");
    assertThat(provenance).containsText("Grounding model: grounding-effective");
    assertThat(provenance).containsText("Answer cache: hit");
    assertThat(provenance).containsText("Diagnostics: aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    assertThat(provenance).containsText("Trace: 0123456789abcdef0123456789abcdef");
    assertEquals(0, provenance.locator("img").count());
    page.locator("#chat-model").selectOption("chat-alternative");
    assertThat(provenance).containsText("Answer model: <img src=x onerror=alert(1)>");
    assertThat(page.locator("#chat-log")).not().containsText("Unverified draft text");
    singleCall("POST", "/api/query/stream");
    assertFalse(apiCalls.stream().anyMatch(call -> call.path().startsWith("/api/agent/query")));
    page.route("**/api/feedback", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(200)
            .setContentType("application/json").setBody("{}")));
    page.locator("#chat-log .message.assistant .feedback-details summary").click();
    var feedbackRequest = page.waitForRequest("**/api/feedback", () ->
        page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new Page.GetByRoleOptions().setName("Not helpful").setExact(true)).click());
    assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
        new ObjectMapper().readTree(feedbackRequest.postData()).path("diagnosticId").asText());
  }

  @Test
  void assistantShowsDocumentStatisticsAndUnknownValuesWithTheSource() {
    page.navigate(baseUrl + "/");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.locator("#question").fill("How many pages?");
    page.locator("#ask-button").click();

    var summary = page.locator("#chat-log .message.assistant .source-reference summary");
    assertThat(summary).hasCount(1);
    assertThat(summary).containsText("PDF page 3");
    summary.focus();
    page.keyboard().press("Enter");
    var statistics = page.locator("#chat-log .message.assistant .source-statistics");
    assertThat(statistics).containsText("PDF pages reported by converter 4");
    assertThat(statistics).containsText("presentation slides reported by converter 3");
    assertThat(statistics).containsText("detected pictures 0");
    assertThat(statistics).containsText("detected tables unknown");
    assertThat(statistics).containsText("extracted text characters 100, letters 70, words 20");
    assertThat(statistics).containsText("citation and quotation counts are unknown");
  }

  @Test
  void assistantShowsSourceStatisticsOnANarrowScreen() {
    page.setViewportSize(375, 812);
    page.navigate(baseUrl + "/");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.locator("#question").fill("How many pages?");
    page.locator("#ask-button").click();

    page.locator("#chat-log .message.assistant .source-reference summary").click();
    assertThat(page.locator("#chat-log .message.assistant .source-statistics"))
        .containsText("PDF pages reported by converter 4");
    assertTrue((Boolean) page.evaluate(
        "() => document.documentElement.scrollWidth <= document.documentElement.clientWidth"));
  }

  @Test
  void assistantReplacesTheDraftWithTheErrorWhenTheStreamFailsAndKeepsTheQuestion() {
    page.navigate(baseUrl + "/");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.route("**/api/agent/query/stream", route -> route.resume(
        new com.microsoft.playwright.Route.ResumeOptions().setUrl(baseUrl + "/api/query/stream-failure")));

    page.locator("#question").fill("When does the maintenance window start?");
    page.locator("#ask-button").click();

    assertThat(page.locator("#chat-log .message.assistant.error .message-body"))
        .hasText("The model stopped responding.");
    assertThat(page.locator("#chat-log")).not().containsText("Unverified draft text");
    assertThat(page.locator("#question")).hasValue("When does the maintenance window start?");
  }

  @Test
  void everyPageMeetsTheBasicAccessibilityRules() {
    for (boolean anonymous : new boolean[] {false, true}) {
      signedIn = !anonymous;
      for (String path : List.of("/", "/files", "/demo.html")) {
        page.navigate(baseUrl + path);
        page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);

        @SuppressWarnings("unchecked")
        List<String> violations = (List<String>) page.evaluate(ACCESSIBILITY_AUDIT);

        assertEquals(List.of(), violations,
            "Accessibility violations on " + path + (anonymous ? " (anonymous)" : " (signed in)"));
      }
    }
  }

  // Dependency-free subset of WCAG checks: document language and title, one main landmark, at least
  // one h1, no skipped heading levels, unique ids, image alternatives, and accessible names for
  // every visible form control, button, link, and disclosure summary.
  private static final String ACCESSIBILITY_AUDIT = """
      () => {
        const violations = [];
        const describe = el => el.tagName.toLowerCase() + (el.id ? '#' + el.id : '')
            + (el.className && typeof el.className === 'string' ? '.' + el.className.trim().split(/\\s+/).join('.') : '');
        const visible = el => el.checkVisibility({ visibilityProperty: true });
        const labelledBy = el => (el.getAttribute('aria-labelledby') || '').split(/\\s+/)
            .map(id => document.getElementById(id)).filter(Boolean)
            .map(ref => ref.textContent.trim()).join(' ');
        const text = el => [...el.childNodes].map(node => node.nodeType === Node.TEXT_NODE ? node.textContent
            : node.nodeType === Node.ELEMENT_NODE && node.getAttribute('aria-hidden') !== 'true'
              ? (node.tagName === 'IMG' ? node.getAttribute('alt') || '' : text(node)) : '').join('').trim();
        const name = el => (el.getAttribute('aria-label') || '').trim() || labelledBy(el)
            || [...(el.labels || [])].map(label => label.textContent.trim()).join(' ')
            || (el.getAttribute('title') || '').trim();

        if (!document.documentElement.lang) violations.push('html has no lang attribute');
        if (!document.title.trim()) violations.push('document has no title');
        if (document.querySelectorAll('main, [role=main]').length !== 1) violations.push('page needs exactly one main landmark');
        const headings = [...document.querySelectorAll('h1, h2, h3, h4, h5, h6')];
        if (!headings.some(h => h.tagName === 'H1')) violations.push('page has no h1');
        headings.reduce((previous, heading) => {
          const level = Number(heading.tagName[1]);
          if (level > previous + 1) violations.push('heading level skipped at ' + describe(heading));
          return level;
        }, 0);
        const ids = {};
        document.querySelectorAll('[id]').forEach(el => { ids[el.id] = (ids[el.id] || 0) + 1; });
        Object.entries(ids).filter(([, count]) => count > 1).forEach(([id]) => violations.push('duplicate id ' + id));
        document.querySelectorAll('img:not([alt])').forEach(img => violations.push('image without alt: ' + describe(img)));
        document.querySelectorAll('input:not([type=hidden]), select, textarea').forEach(control => {
          if (visible(control) && !name(control)) violations.push('form control without accessible name: ' + describe(control));
        });
        document.querySelectorAll('button, a[href], summary, [role=button]').forEach(control => {
          if (visible(control) && !name(control) && !text(control)) violations.push('control without accessible name: ' + describe(control));
        });
        return violations;
      }
      """;

  private static ApiCall singleCall(String method, String path) {
    List<ApiCall> matching = apiCalls.stream()
        .filter(call -> call.method().equals(method) && call.path().equals(path))
        .toList();
    assertEquals(1, matching.size(), "Expected exactly one " + method + " " + path + " but saw " + apiCalls);
    return matching.getFirst();
  }

  static Map<String, String> readSecurityHeaders(Path configuration) throws IOException {
    Map<String, String> headers = new LinkedHashMap<>();
    for (String line : Files.readAllLines(configuration)) {
      Matcher matcher = NGINX_HEADER.matcher(line);
      if (matcher.matches()) {
        headers.put(matcher.group(1), matcher.group(2) != null ? matcher.group(2) : matcher.group(3));
      }
    }
    if (!headers.containsKey("Content-Security-Policy")) {
      throw new IllegalStateException("No Content-Security-Policy found in " + configuration);
    }
    return headers;
  }

  private static void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getPath();
      if (path.startsWith("/api/")) {
        handleApi(exchange, path);
        return;
      }
      // Mirrors the rewrites in frontend-service/nginx/default.conf.
      String resource = switch (path) {
        case "/" -> "index.html";
        case "/files" -> "files.html";
        default -> path.substring(1);
      };
      Path file = publicDirectory.resolve(resource).normalize();
      if (!file.startsWith(publicDirectory) || !Files.isRegularFile(file)) {
        respond(exchange, 404, "text/plain; charset=utf-8", "Not found");
        return;
      }
      String name = file.getFileName().toString();
      String type = CONTENT_TYPES.getOrDefault(
          name.substring(name.lastIndexOf('.') + 1), "application/octet-stream");
      securityHeaders.forEach(exchange.getResponseHeaders()::set);
      byte[] content = Files.readAllBytes(file);
      exchange.getResponseHeaders().set("Content-Type", type);
      exchange.sendResponseHeaders(200, content.length);
      exchange.getResponseBody().write(content);
    }
  }

  private static void handleApi(HttpExchange exchange, String path) throws IOException {
    String method = exchange.getRequestMethod();
    Map<String, String> headers = new LinkedHashMap<>();
    exchange.getRequestHeaders().forEach((name, values) ->
        headers.put(name.toLowerCase(java.util.Locale.ROOT), String.join(",", values)));
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    apiCalls.add(new ApiCall(method, path, headers, body));

    if (path.equals("/api/csrf")) {
      json(exchange, 200, "{\"token\":\"" + CSRF_TOKEN + "\"}");
      return;
    }
    if (!signedIn) {
      // Spring answers anonymous /api/ calls with a bare 401 (HttpStatusEntryPoint).
      exchange.sendResponseHeaders(401, -1);
      return;
    }
    if (!method.equals("GET") && !CSRF_TOKEN.equals(headers.get("x-xsrf-token"))) {
      json(exchange, 403, "{\"detail\":\"Invalid CSRF token\"}");
      return;
    }
    String route = method + " " + path;
    switch (route) {
      case "GET /api/me" -> json(exchange, 200, "{\"subject\":\"smoke-user\",\"authorities\":[\"ROLE_USER\"]}");
      case "GET /api/workspaces" -> json(exchange, 200,
          "[{\"id\":\"" + WORKSPACE_ID + "\",\"name\":\"Personal workspace\",\"role\":\"OWNER\"}]");
      case "GET /api/storage" -> json(exchange, 200, STORAGE);
      case "GET /api/indexing-jobs" -> json(exchange, 200, "[" + REVIEW_JOB + "]");
      case "GET /api/documents" -> json(exchange, 200,
          "[{\"id\":\"doc-1\",\"source\":\"" + UPLOADS + "handbook.pdf\",\"chunks\":4}]");
      case "GET /api/documents/doc-1/statistics" -> json(exchange, 200, documentStatistics);
      case "GET /api/pipeline-info" -> json(exchange, 200, PIPELINE_INFO);
      case "GET /api/models" -> json(exchange, 200, """
          {"chatModels":["chat-default","chat-alternative"],"defaultChatModel":"chat-default",
           "plannerModels":["planner-default","planner-alternative"],"defaultPlannerModel":"planner-default"}
          """);
      case "GET /api/feedback/summary" -> json(exchange, 200,
          "{\"totalResponses\":4,\"helpfulResponses\":3,\"unhelpfulResponses\":1,\"helpfulRatePercent\":75.0}");
      case "POST /api/indexing-jobs/s3" -> json(exchange, 202, QUEUED_JOB);
      case "POST /api/query" -> json(exchange, 200, "{" + ANSWER + "}");
      case "POST /api/agent/query" -> json(exchange, 200,
          "{" + ANSWER.replace("\"plannerModelId\":null", "\"plannerModelId\":\"planner-effective\"")
              + "," + AGENT_TRACE + "}");
      // The draft differs from the result, as it does when grounding replaces an unverified draft.
      case "POST /api/query/stream" -> respond(exchange, 200, "text/event-stream;charset=UTF-8",
          "event: draft\ndata: {\"text\":\"Unverified \"}\n\n"
              + "event: draft\ndata: {\"text\":\"draft text\"}\n\n"
              + "event: result\ndata: " + oneLine("{" + ANSWER + "}") + "\n\n");
      case "POST /api/agent/query/stream" -> respond(exchange, 200, "text/event-stream;charset=UTF-8",
          "event: step\ndata: {\"tool\":\"planner\",\"status\":\"completed\",\"title\":\"Plan the task\","
              + "\"detail\":\"Selected 1 workspace search query.\",\"durationMillis\":3}\n\n"
              + "event: draft\ndata: {\"text\":\"Unverified draft text\"}\n\n"
              + "event: result\ndata: " + oneLine("{"
                  + ANSWER.replace("\"plannerModelId\":null", "\"plannerModelId\":\"planner-effective\"")
                  + "," + AGENT_TRACE + "}") + "\n\n");
      case "POST /api/query/stream-failure" -> respond(exchange, 200, "text/event-stream;charset=UTF-8",
          "event: draft\ndata: {\"text\":\"Unverified draft text\"}\n\n"
              + "event: error\ndata: {\"status\":503,\"message\":\"The model stopped responding.\"}\n\n");
      default -> json(exchange, 404, "{\"detail\":\"No stub for " + route + "\"}");
    }
  }

  /** An event's data must stay on one line; the JSON fixtures are text blocks. */
  private static String oneLine(String json) {
    return json.replaceAll("\\s*\\R\\s*", "");
  }

  private static void json(HttpExchange exchange, int status, String body) throws IOException {
    respond(exchange, status, "application/json", body);
  }

  private static void respond(HttpExchange exchange, int status, String contentType, String body)
      throws IOException {
    byte[] content = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", contentType);
    exchange.sendResponseHeaders(status, content.length);
    exchange.getResponseBody().write(content);
  }

  // Shapes follow ApiModels.StorageUsageResponse, IndexingJobResponse, and PipelineInfoResponse.
  private static final String STORAGE = """
      {"s3UsedBytes":3500000,"s3LimitBytes":1000000000,"indexUsedBytes":12000,"indexLimitBytes":1000000000,
       "files":[
        {"key":"%1$shandbook.pdf","filename":"handbook.pdf","sizeBytes":2000000,"indexed":true,"indexable":true,
         "chunks":4,"indexedBytes":12000,"status":"COMPLETED","stage":"COMPLETED","errorMessage":null},
        {"key":"%1$scontract.docx","filename":"contract.docx","sizeBytes":1400000,"indexed":false,"indexable":true,
         "chunks":0,"indexedBytes":0,"status":"AWAITING_APPROVAL","stage":"REVIEW_PENDING","errorMessage":null},
        {"key":"%1$snotes.txt","filename":"notes.txt","sizeBytes":100000,"indexed":false,"indexable":true,
         "chunks":0,"indexedBytes":0,"status":"UPLOADED","stage":null,"errorMessage":null}]}
      """.formatted(UPLOADS);

  private static final String JOB = """
      {"id":"%s","source":"%s","status":"%s","stage":"%s","chunks":0,"errorMessage":null,"jobType":"INDEX",
       "reviewFindings":%s,"screenedAt":%s,"submittedBy":"smoke-user","uploadedBy":"smoke-user",
       "uploadedAt":"2026-01-01T10:00:00Z","reviewedBy":null,"reviewedAt":null,"indexedDocumentId":null,
       "indexedAt":null,"attemptCount":0,"nextAttemptAt":null}
      """;

  private static final String REVIEW_JOB = JOB.formatted(
      "aaaaaaaa-0000-0000-0000-000000000001", UPLOADS + "contract.docx", "AWAITING_APPROVAL", "REVIEW_PENDING",
      "\"[]\"", "\"2026-01-01T10:01:00Z\"");

  private static final String QUEUED_JOB = JOB.formatted(
      "aaaaaaaa-0000-0000-0000-000000000002", UPLOADS + "notes.txt", "QUEUED", "QUEUED", "null", "null");

  // Shapes follow ApiModels.QueryResponse and AgentQueryResponse.
  private static final String ANSWER = """
      "answer":"The maintenance window starts on Sunday at 02:00.",
      "sources":[{"documentId":"doc-1","source":"%shandbook.pdf","chunk":2,
                  "excerpt":"The quarterly maintenance window starts on Sunday at 02:00.",
                  "pageNumber":3,"statistics":{"physicalPages":4,"slideCount":3,"detectedPictures":0,"detectedTables":null,
                    "characters":100,"letters":70,"words":20}}],
      "executionMetadata":{"answerModelId":"<img src=x onerror=alert(1)>","plannerModelId":null,
                           "groundingModelId":"grounding-effective","answerCacheHit":true,
                           "diagnosticId":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                           "traceId":"0123456789abcdef0123456789abcdef"}
      """.formatted(UPLOADS);

  private static final String AGENT_TRACE = """
      "steps":[
       {"tool":"workspace-search","status":"completed","title":"Search workspace",
        "detail":"Planned query: maintenance window start. Executed in the bounded combined search run.",
        "durationMillis":12},
       {"tool":"answer","status":"completed","title":"Compose answer","detail":"Answered from 1 passage.",
        "durationMillis":3}],
      "comparison":null,"maxSteps":4
      """;

  private static final String PIPELINE_INFO = """
      {"provider":"Offline demo mode","embeddingService":"Deterministic local embedding implementation",
       "embeddingModel":"hash-based demo embeddings","embeddingDimensions":3584,
       "rerankService":"No external reranker call","rerankModel":"pass-through",
       "chatService":"No external chat LLM call","chatModel":"canned demo response",
       "agentPlanner":"Deterministic local single-query planner · no provider calls",
       "agentTools":"Workspace hybrid search; indexed text/Markdown/CSV/PDF paragraph comparison",
       "maxAgentSearches":3,"chatContextTokens":null,"agentPlannerContextTokens":null,
       "transcriptionService":"Unavailable in offline mode",
       "stages":[
        {"name":"Data preparation","packageName":"com.begics.rag.preparation","components":["Load","Split"]},
        {"name":"Retrieval","packageName":"com.begics.rag.retrieval","components":["Hybrid search"]},
        {"name":"Generation","packageName":"com.begics.rag.generation","components":["LLM"]}]}
      """;
}
