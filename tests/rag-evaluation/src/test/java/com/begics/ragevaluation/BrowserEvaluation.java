package com.begics.ragevaluation;

import static com.begics.ragevaluation.EvaluationAssertions.assertCompletedTool;
import static com.begics.ragevaluation.EvaluationAssertions.assertSource;
import static com.begics.ragevaluation.EvaluationAssertions.readStreamResult;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.FilePayload;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Browser workflows through the Files and Assistant pages. */
final class BrowserEvaluation {
  private BrowserEvaluation() {}

  /** Uploads through the Files page, then asks through the Assistant page as a user would. */
  static void runBrowserEvaluation(RagEvaluationSession session) {
    String filename = "browser-eval-" + UUID.randomUUID() + ".txt";
    String code = "LUMEN-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    String body = "Synthetic test document. The fictional project LUMEN has reference code " + code + ".";
    var page = session.page();
    // Created before the page loads so the workspace is in the selector.
    String workspace = session.createWorkspace("JUnit browser " + UUID.randomUUID());
    page.navigate(session.baseUrl() + "/files");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(workspace);
    page.locator("#file-input").setInputFiles(new FilePayload(filename, "text/plain",
        body.getBytes(StandardCharsets.UTF_8)));
    Response upload = page.waitForResponse(
        candidate -> candidate.url().contains("/api/uploads") && "POST".equals(candidate.request().method()),
        () -> page.locator("#upload-button").click());
    assertTrue(upload.ok(), "The browser upload returned HTTP " + upload.status() + ": " + upload.text());

    String key = waitForUploadedFile(session, filename, Duration.ofSeconds(30));
    session.trackUploadedKey(key);
    session.indexUploadedKey(key, filename);
    page.navigate(session.baseUrl() + "/");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(session.currentWorkspaceId());
    String question = "What is the reference code for the fictional project LUMEN?";
    page.locator("#question").fill(question);
    // -Drag.evaluation.agentic=false asks directly, for local models too small to plan reliably.
    if (!Boolean.parseBoolean(System.getProperty("rag.evaluation.agentic", "true"))) {
      page.locator("details.advanced-settings summary").click();
      page.locator("#agentic-enabled").uncheck();
    }
    boolean agentic = page.locator("#agentic-enabled").isChecked();
    String endpoint = agentic ? "/api/agent/query/stream" : "/api/query/stream";
    Response response = page.waitForResponse(
        candidate -> candidate.url().endsWith(endpoint) && "POST".equals(candidate.request().method()),
        new com.microsoft.playwright.Page.WaitForResponseOptions().setTimeout(300_000),
        () -> page.locator("#ask-form button[type='submit']").click());
    assertTrue(response.ok(), "The browser query returned HTTP " + response.status() + ".");
    JsonNode answer = readStreamResult(response);
    assertTrue(answer.path("answer").asText().contains(code), "The UI answer must contain the synthetic fact.");
    assertSource(answer, filename);
    if (agentic) {
      assertCompletedTool(answer, "planner");
      assertCompletedTool(answer, "evidence-and-answer");
    }
  }

  static void runOllamaContextBrowserEvaluation(RagEvaluationSession session, JsonNode pipeline) {
    String expectedText = session.setting("EXPECTED_CONTEXT_TOKENS", "32768");
    int expectedTokens = Integer.parseInt(expectedText);
    assertEquals(expectedTokens, pipeline.path("chatContextTokens").asInt());
    assertEquals(expectedTokens, pipeline.path("agentPlannerContextTokens").asInt());
    String transcriptionService = pipeline.path("transcriptionService").asText();
    assertFalse(transcriptionService.isBlank());

    var page = session.page();
    page.locator("[data-pipeline-model='chat-summary']").waitFor();
    page.locator("[data-pipeline-model='planner-summary']").waitFor();
    page.locator("[data-pipeline-model='transcription-summary']").waitFor();
    String expectedLabel = "configured context: " + String.format("%,d", expectedTokens) + " tokens";
    page.waitForFunction("""
        label => {
          const chat = document.querySelector('[data-pipeline-model="chat-summary"]');
          const planner = document.querySelector('[data-pipeline-model="planner-summary"]');
          return chat?.textContent?.includes(label) && planner?.textContent?.includes(label);
        }
        """, expectedLabel);
    assertEquals(transcriptionService,
        page.locator("[data-pipeline-model='transcription-summary']").textContent().trim());

    String workspaceId = session.createWorkspace("JUnit context browser " + UUID.randomUUID());
    page.locator("#workspace-select").selectOption(workspaceId);
    String question = "Check that my question survives signing in again.";
    page.route("**/api/agent/query", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setStatus(401).setContentType("application/json").setBody("{\"detail\":\"Unauthorized\"}")));
    page.locator("#question").fill(question);
    page.locator("#ask-form").evaluate("(form) => form.requestSubmit()");
    Locator signIn = page.getByRole(com.microsoft.playwright.options.AriaRole.LINK,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Sign in again"));
    signIn.waitFor();
    assertEquals(question, page.locator("#question").inputValue());
    assertTrue(page.locator("#chat-status").textContent().contains("Your question is still in the box"));
    page.route("**/oauth2/authorization/keycloak", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(200).setContentType("text/plain")
            .setBody("Simulated Keycloak sign-in redirect.")));
    signIn.click();
    page.waitForURL(url -> url.contains("/oauth2/authorization/keycloak"));
    page.navigate(session.baseUrl() + "/");
    page.waitForFunction("question => document.querySelector('#question')?.value === question", question);
    assertEquals(null, page.evaluate("() => sessionStorage.getItem('rag-pending-question')"));
  }

  private static String waitForUploadedFile(
      RagEvaluationSession session, String filename, Duration timeout) {
    Instant deadline = Instant.now().plus(timeout);
    while (Instant.now().isBefore(deadline)) {
      JsonNode storage = session.api("GET", "/api/storage", session.currentWorkspaceId(), null, null);
      for (JsonNode file : storage.path("files")) {
        if (filename.equals(file.path("filename").asText())) return file.path("key").asText();
      }
      session.page().waitForTimeout(500);
    }
    throw new AssertionError("The uploaded synthetic file was not visible in workspace storage.");
  }
}
