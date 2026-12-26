package com.begics.ragevaluation;

import static com.begics.ragevaluation.EvaluationAssertions.assertCompletedTool;
import static com.begics.ragevaluation.EvaluationAssertions.assertSource;
import static com.begics.ragevaluation.EvaluationAssertions.readStreamResult;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.FilePayload;
import java.nio.charset.StandardCharsets;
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
    java.util.List<String> apiFailures = new java.util.concurrent.CopyOnWriteArrayList<>();
    page.onResponse(candidate -> {
      if (candidate.url().contains("/api/") && candidate.status() >= 400) {
        apiFailures.add(candidate.request().method() + " " + java.net.URI.create(candidate.url()).getPath()
            + " -> " + candidate.status());
      }
    });
    // Created before the page loads so the workspace is in the selector.
    String workspace = session.createWorkspace("JUnit browser " + UUID.randomUUID());
    page.navigate(session.baseUrl() + "/files");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(workspace);
    page.evaluate("() => openAddFiles('upload')");
    page.locator("#auto-screen").uncheck(); // the session screens and approves the file below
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
    // Deep always plans its searches; -Drag.evaluation.agentic=false asks directly instead of invoking the planner.
    boolean agentic = Boolean.parseBoolean(System.getProperty("rag.evaluation.agentic", "true"));
    page.locator(".advanced-settings > summary").click();
    page.locator(agentic ? "[data-preset=deep]" : "[data-preset=balanced]").click();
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
    assertTrue(apiFailures.isEmpty(), "The workflow hit failing API calls: " + apiFailures);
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
