package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Assistant page: chat, deployment-fixed models, sources, errors and sign-out. */
@Tag("frontend")
class FrontendAssistantSmokeTest extends FrontendSmokeSupport {
  @Test
  void bothAssistantsOmitInvoiceExtractionActions() {
    for (String origin : java.util.List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      assertThat(page.locator("body")).not().containsText("Extract invoice data");
      assertThat(page.locator("#current-models")).not().containsText("invoice extraction");
    }
  }

  @Test
  void nextServiceAsksFirstAndKeepsEvidenceBelowTheAnswerAtMobileAndDesktopWidths() {
    page.setViewportSize(375, 812);
    page.navigate(nextBaseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");

    assertThat(page.locator("#workspace")).hasAttribute("data-view", "ask");
    assertThat(page.locator("#question")).isVisible();
    assertThat(page.locator("#prepare-document")).isVisible();
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));

    page.locator("#question").fill("When is maintenance scheduled?");
    page.locator("#ask-button").click();
    assertThat(page.locator(".message.assistant .sources-heading")).hasText("Sources");
    assertThat(page.locator(".message.assistant .message-body"))
        .containsText("The maintenance window starts on Sunday at 02:00.");
    var sources = page.locator(".message.assistant .source-reference");
    assertThat(sources).hasCount(1);
    // Sources are visible cards, not folded rows.
    assertThat(sources.locator(".source-excerpt")).isVisible();
    String answer = page.locator(".message.assistant .message-body").innerText();
    assertTrue(answer.indexOf("The maintenance window starts on Sunday at 02:00.") < answer.indexOf("Sources"));

    page.setViewportSize(1280, 800);
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }

  @Test
  void aLargeWorkspaceListsAWindowOfStoredFilesAndGrowsOnRequestInTheClassicClient() {
    StringBuilder files = new StringBuilder();
    for (int i = 0; i < 120; i++) {
      if (i > 0) files.append(',');
      String name = "file-" + String.format("%04d", i) + ".txt";
      files.append("{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":100,"
          + "\"indexed\":true,\"indexable\":true,\"chunks\":1,\"indexedBytes\":100,"
          + "\"status\":\"COMPLETED\",\"stage\":\"COMPLETED\",\"errorMessage\":null}");
    }
    String storage = "{\"s3UsedBytes\":12000,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":12000,"
        + "\"indexLimitBytes\":1000000000,\"files\":[" + files + "]}";
    for (String origin : java.util.List.of(baseUrl)) {
      page.route("**/api/storage", route -> route.fulfill(
          new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json").setBody(storage)));
      page.navigate(origin + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      if (page.locator("#prepare-document").count() > 0) page.locator("#prepare-document").click();
      page.evaluate("() => document.querySelectorAll('details').forEach(panel => { panel.open = true; })");
      assertThat(page.locator("#indexed-file-list li.file-row")).hasCount(50);
      assertThat(page.locator("#file-count")).hasText("120");
      assertThat(page.locator("#indexed-file-list .indexed-more button"))
          .hasText("Show 50 more (70 not shown)");
      page.locator("#indexed-file-list .indexed-more button").click();
      assertThat(page.locator("#indexed-file-list li.file-row")).hasCount(100);
      assertEquals("file-0050.txt", page.evaluate(
          "() => document.activeElement.closest('li').querySelector('.file-name').textContent"),
          origin + " focus moves to the first added row");
      page.locator("#indexed-file-list .indexed-more button").click();
      assertThat(page.locator("#indexed-file-list li.file-row")).hasCount(120);
      assertThat(page.locator("#indexed-file-list .indexed-more")).hasCount(0);
      page.unrouteAll();
    }
  }

  @Test
  void assistantExplainsTheRagWorkflowInThreePhases() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator(".rag-overview summary")).hasText("How this works: from documents to cited answers");
    page.locator(".rag-overview summary").click();
    assertThat(page.locator(".rag-phase")).hasCount(3);
    assertThat(page.locator(".rag-phase-prepare")).containsText("Data preparation");
    assertThat(page.locator(".rag-phase-retrieve")).containsText("searched by wording and by meaning");
    assertThat(page.locator(".rag-phase-generate")).containsText("limited to evidence retrieved for this question");
  }

  private static String job(String status, String source) {
    String stage = switch (status) {
      case "AWAITING_APPROVAL" -> "REVIEW_PENDING";
      case "PROCESSING" -> "EMBEDDING";
      case "COMPLETED" -> "COMPLETED";
      default -> "SCREENING";
    };
    return JOB.formatted("aaaaaaaa-0000-0000-0000-000000000010", source, status, stage,
        "\"[]\"", "\"2026-01-01T10:01:00Z\"");
  }
  @Test
  void enforcesUploadBoundaries() {
    page.navigate(baseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    for (String[] scenario : new String[][] {
        {"50", "1", "Upload 50 selected files"},
        {"51", "1", "Select at most 50 files"},
        {"1", "52428800", "Upload 1 selected file"},
        {"1", "52428801", "A file exceeds 52.4 MB"},
        {"5", "52428800", "Upload 5 selected files"},
        {"6", "52428800", "Batch exceeds 262.1 MB"}
    }) {
      page.evaluate("""
          ([count, size]) => {
            selectedFiles = Array.from({length: Number(count)}, (_, i) =>
              ({name: `file-${i}.txt`, size: Number(count) === 6 && i === 5 ? 1 : Number(size)}));
            updateFileSelection();
          }

          """, java.util.List.of(scenario[0], scenario[1]));
      assertThat(page.locator("#upload-button")).hasText(scenario[2]);
    }
  }

  @Test
  void displaysAndEnforcesConfiguredUploadLimits() {
    page.route("**/api/limits", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"fileBytes\":4,\"batchFiles\":2,\"batchBytes\":6,"
                + "\"storageBytes\":100,\"indexBytes\":100,\"extractedCharacters\":5}")));
    page.navigate(baseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertThat(page.locator("#upload-limit")).containsText("2 files per batch, 4 bytes per file");
    page.evaluate("() => { selectedFiles = [{name: 'big.txt', size: 5}]; updateFileSelection(); }");
    assertThat(page.locator("#upload-button")).hasText("A file exceeds 4 bytes");
  }

  @Test
  void profiledRequestMeasuresFinalResponseAndHonorsExplicitTimeout() throws IOException {
    page.navigate(baseUrl + "/assistant");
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
  void modelAssignmentsAreDeploymentFixedAndNoCatalogIsRequested() {
    page.navigate(baseUrl + "/assistant");
    page.locator("details.advanced-settings summary").click();
    assertThat(page.locator(".advanced-options")).containsText("fixed by deployment configuration");
    assertThat(page.locator("#chat-model")).hasCount(0);
    assertThat(page.locator("#planner-model")).hasCount(0);
    assertFalse(apiCalls.stream().anyMatch(call -> call.path().equals("/api/models")));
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
    page.navigate(baseUrl + "/assistant");
    page.locator("#logout-button").click();
    page.waitForURL("https://identity.example/signed-out");
  }

  @Test
  void logoutMissingDestinationReportsFailureInsteadOfClaimingSuccess() {
    page.route("**/logout", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(204)));
    page.navigate(baseUrl + "/assistant");
    page.locator("#logout-button").click();
    assertThat(page.locator("#chat-status")).containsText("Logout failed:");
    assertEquals(baseUrl + "/assistant", page.url());
  }

  @Test
  void assistantPutsChatBeforeExplanatorySectionsInVisualAndDocumentOrder() {
    page.setViewportSize(1280, 800);
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator(".page-heading")).containsText(
        "Get a grounded answer, then inspect the passages behind it.");
    assertThat(page.locator("#question")).isVisible();
    assertTrue((Boolean) page.evaluate("""
        () => {
          const chat = document.querySelector('.workspace');
          const models = document.querySelector('.ask-technical-details');
          const input = document.querySelector('#question').getBoundingClientRect();
          return !!(chat.compareDocumentPosition(models) & Node.DOCUMENT_POSITION_FOLLOWING)
            && chat.getBoundingClientRect().top < models.getBoundingClientRect().top
            && input.top < innerHeight;
        }
        """));
    page.setViewportSize(390, 844);
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
    assertTrue((Boolean) page.evaluate("""
        () => document.querySelector('.workspace').getBoundingClientRect().top
          < document.querySelector('.ask-technical-details').getBoundingClientRect().top
        """));
  }

  @Test
  void assistantDisablesTheChatForAnonymousVisitors() {
    signedIn = false;

    page.navigate(baseUrl + "/assistant");

    assertThat(page.locator("#login-link")).isVisible();
    assertThat(page.locator("#question")).isDisabled();
    assertThat(page.locator("#ask-button")).isDisabled();
    assertThat(page.locator("#account-name")).isEmpty();
  }

  @Test
  void brokeredUserCanUseAssistantWithoutAdministrativeNavigation() {
    page.route("**/api/me", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(200)
            .setContentType("application/json")
            .setBody("{\"subject\":\"github-user\",\"authorities\":[\"ROLE_USER\"]}")));
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#question")).isEnabled();
    assertThat(page.locator("#ask-button")).isEnabled();
    assertThat(page.locator("nav a[href='/files']")).isHidden();
    assertThat(page.locator("nav a[href='/ops']")).isHidden();
    page.locator("#question").fill("When is the maintenance window?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-status")).containsText("Agent completed");
    assertEquals(1, apiCalls.stream().filter(call -> call.path().equals("/api/agent/query/stream")).count());
    assertThat(page.locator("#logout-button")).isVisible();
  }

  @Test
  void assistantUsesDeploymentFixedModelsForAgentAndDirectQuestions() throws IOException {
    page.navigate(baseUrl + "/assistant");
    page.locator("details.advanced-settings summary").click();
    assertThat(page.locator(".advanced-options")).containsText("fixed by deployment configuration");
    page.locator("#question").fill("Selected models?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-status")).containsText("Agent completed");
    var agentBody = new ObjectMapper().readTree(singleCall("POST", "/api/agent/query/stream").body());
    assertFalse(agentBody.has("chatModel"));
    assertFalse(agentBody.has("plannerModel"));
    page.locator("#agentic-enabled").uncheck();
    page.locator("#question").fill("Direct models?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant")).hasCount(2);
    var directBody = new ObjectMapper().readTree(singleCall("POST", "/api/query/stream").body());
    assertFalse(directBody.has("chatModel"));
    assertFalse(directBody.has("plannerModel"));
  }

  @Test
  void assistantLoadsTheWorkspaceAndAnswersThroughTheAgentByDefault() {
    page.navigate(baseUrl + "/assistant");

    assertThat(page.locator("#account-name")).hasText("smoke-user");
    assertThat(page.locator("#login-link")).isHidden();
    assertThat(page.locator("#workspace-select")).hasValue(WORKSPACE_ID);
    assertThat(page.locator("[data-pipeline-model=embedding-summary]")).containsText("Offline test mode");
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
    page.navigate(baseUrl + "/assistant");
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
    assertThat(provenance).containsText("s in browser");
    assertThat(provenance).containsText("1 source passage");
    assertThat(provenance).containsText("Answer model: <img src=x onerror=alert(1)>");
    assertThat(provenance).containsText("Grounding model: grounding-effective");
    assertThat(provenance).containsText("Answer cache: hit");
    assertThat(provenance).containsText("Diagnostics: aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    assertThat(provenance).containsText("Trace: 0123456789abcdef0123456789abcdef");
    page.route("**/api/query-diagnostics/*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"verification\":\"CACHE_HIT_NO_NEW_VERIFICATION\","
                + "\"searchDurationMs\":56,\"rerankDurationMs\":7,"
                + "\"plannerDurationMs\":88,\"plannerModelId\":\"planner-test\"}")));
    page.locator(".diagnostic-trace summary").click();
    assertThat(page.locator(".diagnostic-trace")).containsText("Unmarked steps were not recorded");
    assertThat(page.locator(".diagnostic-trace [data-step=search]")).containsText("56 ms");
    assertThat(page.locator(".diagnostic-trace [data-step=rerank]")).containsText("7 ms");
    assertThat(page.locator(".diagnostic-trace [data-step=plan]")).containsText("88 ms");
    assertThat(page.locator(".diagnostic-trace")).containsText("Planner model: planner-test");
    assertThat(page.locator(".diagnostic-trace [data-step=answer]")).hasClass(
        java.util.regex.Pattern.compile(".*is-on-path.*"));
    assertThat(page.locator(".diagnostic-trace [data-step=check]")).not().hasClass(
        java.util.regex.Pattern.compile(".*is-skipped.*"));
    assertEquals(0, provenance.locator("img").count());
    assertThat(page.locator("#chat-log")).not().containsText("Unverified draft text");
    singleCall("POST", "/api/query/stream");
    assertFalse(apiCalls.stream().anyMatch(call -> call.path().startsWith("/api/agent/query")));
    page.route("**/api/feedback", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(200)
            .setContentType("application/json").setBody("{}")));
    assertThat(page.locator("#chat-log .message.assistant .feedback-question")).isVisible();
    // The answer, its sources, diagnostics and feedback controls are also touch-sized on a phone.
    page.setViewportSize(375, 812);
    assertEquals("[]", String.valueOf(page.evaluate(SMALL_TARGETS)));
    page.setViewportSize(1280, 812);
    var feedbackRequest = page.waitForRequest("**/api/feedback", () ->
        page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new Page.GetByRoleOptions().setName("Not helpful").setExact(true)).click());
    assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
        new ObjectMapper().readTree(feedbackRequest.postData()).path("diagnosticId").asText());
  }

  @Test
  void assistantShowsDocumentStatisticsAndUnknownValuesWithTheSource() {
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.locator("#question").fill("How many pages?");
    page.locator("#ask-button").click();

    assertThat(page.locator("#chat-log .message.assistant .source-title")).containsText("PDF page 3");
    var summary = page.locator("#chat-log .message.assistant .source-reference summary");
    assertThat(summary).hasCount(1);
    assertThat(summary).hasText("Document statistics");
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
    page.navigate(baseUrl + "/assistant");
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
    page.navigate(baseUrl + "/assistant");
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
  void showsDemoCapacityAdviceWhenWorkspacesCannotBeLoaded() {
    page.route("**/api/workspaces", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(503)
            .setContentType("application/problem+json")
            .setBody("{\"detail\":\"The demo is full. Wait and refresh the page.\"}")));
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#chat-status")).containsText("The demo is full. Wait and refresh the page.");
    assertThat(page.locator("#logout-button")).isVisible();
    assertThat(page.locator("#question")).isDisabled();
    browserErrors.removeIf(error -> error.equals("HTTP 503: " + baseUrl + "/api/workspaces")
        || error.contains("status of 503"));
  }

  @Test
  void showsQuestionLimitAdviceAndKeepsTheQuestion() {
    page.route("**/api/agent/query/stream", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(429)
            .setContentType("application/problem+json")
            .setBody("{\"detail\":\"Wait 20 seconds, then try again.\"}")));
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#question")).isEnabled();
    page.locator("#question").fill("What is in my document?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant.error .message-body"))
        .containsText("Wait 20 seconds, then try again.");
    assertThat(page.locator("#question")).hasValue("What is in my document?");
    browserErrors.removeIf(error -> error.equals("HTTP 429: " + baseUrl + "/api/agent/query/stream")
        || error.contains("status of 429"));
  }
}
