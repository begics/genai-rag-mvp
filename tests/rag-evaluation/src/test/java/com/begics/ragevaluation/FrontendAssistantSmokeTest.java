package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Assistant page: chat, model selection, sources, errors and sign-out. */
@Tag("frontend")
class FrontendAssistantSmokeTest extends FrontendSmokeSupport {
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
  void externalAnswerModelIsDisclosedNextToTheModelChoice() {
    page.route("**/api/models", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions()
            .setContentType("application/json")
            .setBody("""
                {"chatModels":["external/strong-model","answer-alternative"],
                 "defaultChatModel":"external/strong-model",
                 "plannerModels":["planner-default"],"defaultPlannerModel":"planner-default"}
                """)));
    page.navigate(baseUrl + "/");
    page.locator("details.advanced-settings summary").click();
    assertThat(page.locator("#chat-model option").first()).hasText("Server default · external/strong-model");
    assertThat(page.locator("#model-selection-status"))
        .containsText("send your question and the retrieved passages to an operator-configured endpoint");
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
  void assistantPutsChatBeforeExplanatorySectionsInVisualAndDocumentOrder() {
    page.setViewportSize(1280, 800);
    page.navigate(baseUrl + "/");
    assertThat(page.locator("#question")).isVisible();
    assertTrue((Boolean) page.evaluate("""
        () => {
          const chat = document.querySelector('.workspace');
          const guide = document.querySelector('#ops-guide');
          const input = document.querySelector('#question').getBoundingClientRect();
          return !!(chat.compareDocumentPosition(guide) & Node.DOCUMENT_POSITION_FOLLOWING)
            && chat.getBoundingClientRect().top < guide.getBoundingClientRect().top
            && input.top < innerHeight;
        }
        """));
    page.setViewportSize(390, 844);
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
    assertTrue((Boolean) page.evaluate("""
        () => document.querySelector('.workspace').getBoundingClientRect().top
          < document.querySelector('#ops-guide').getBoundingClientRect().top
        """));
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
}
