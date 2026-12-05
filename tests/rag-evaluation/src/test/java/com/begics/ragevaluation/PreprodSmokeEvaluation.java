package com.begics.ragevaluation;

import static com.begics.ragevaluation.EvaluationAssertions.assertCompletedTool;
import static com.begics.ragevaluation.EvaluationAssertions.assertSource;
import static com.begics.ragevaluation.EvaluationAssertions.readStreamResult;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Response;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Bounded preprod smoke and per-request model selection suites. */
final class PreprodSmokeEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();

  private PreprodSmokeEvaluation() {}

  static void runPreproductionSmoke(RagEvaluationSession session, JsonNode pipeline) {
    String code = "PREPROD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    String filename = "preprod-smoke-" + UUID.randomUUID() + ".txt";
    session.uploadAndIndex(new RagEvaluationSession.Upload(
        filename, "text/plain", ("Synthetic smoke data only. Project ORION reference code " + code + ".")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    JsonNode answer = session.query("What is the fictional ORION reference code?");
    assertTrue(answer.path("answer").asText().contains(code));
    assertSource(answer, filename);
    JsonNode abstention = session.query("What is the reference code for fictional project SATURN?");
    assertFalse(abstention.path("answer").asText().contains(code));
    String stoppedCode = "STOPPED-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    JsonNode stopped = session.uploadAndCancel(new RagEvaluationSession.Upload(
        "preprod-stop-" + UUID.randomUUID() + ".txt", "text/plain",
        ("Synthetic smoke data only. Project HELIOS reference code " + stoppedCode + ".")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals("CANCELLED", stopped.path("status").asText(), "A stopped file must stay stopped.");
    assertFalse(session.query("What is the fictional HELIOS reference code?").path("answer").asText()
        .contains(stoppedCode), "A stopped file must never become searchable.");
    assertStreamedQueriesAreRateLimited(session);
    try {
      System.out.println("Preprod smoke cost (estimated CHF, not invoice): "
          + AbstentionEvaluation.costSummary(session.currentUsageReport(), true));
    } catch (RuntimeException unavailable) {
      System.out.println("Preprod smoke cost: UNMEASURED (" + unavailable.getClass().getSimpleName() + ")");
    }
  }

  static void runPreproductionModelSelection(RagEvaluationSession session) {
    JsonNode catalog = session.api("GET", "/api/models", null, null, null);
    String chat = alternativeModel(catalog.path("chatModels"), catalog.path("defaultChatModel").asText());
    String planner = alternativeModel(catalog.path("plannerModels"), catalog.path("defaultPlannerModel").asText());
    String filename = "model-selection-" + UUID.randomUUID() + ".txt";
    String code = "MODEL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    session.uploadAndIndex(new RagEvaluationSession.Upload(filename, "text/plain",
        ("Synthetic data only. Project LUMEN reference code is " + code + ".").getBytes(StandardCharsets.UTF_8)));
    String workspace = session.currentWorkspaceId();
    for (String endpoint : List.of("/api/query", "/api/query/stream", "/api/agent/query", "/api/agent/query/stream")) {
      assertEquals(400, session.apiStatusOnce("POST", endpoint, workspace,
          JSON.valueToTree(Map.of("question", "Find LUMEN", "chatModel", "not-enabled"))));
    }
    assertEquals(400, session.apiStatusOnce("POST", "/api/agent/query", workspace,
        JSON.valueToTree(Map.of("question", "Find LUMEN", "plannerModel", "not-enabled"))));
    JsonNode direct = session.api("POST", "/api/query", workspace, JSON.valueToTree(Map.of(
        "question", "What is the fictional LUMEN reference code?", "chatModel", chat)), null);
    assertTrue(direct.path("answer").asText().contains(code));
    assertSource(direct, filename);
    JsonNode agent = session.api("POST", "/api/agent/query", workspace, JSON.valueToTree(Map.of(
        "question", "Find the reference code for fictional LUMEN.", "chatModel", chat,
        "plannerModel", planner)), null);
    assertTrue(agent.path("answer").asText().contains(code));
    assertSource(agent, filename);
    assertCompletedTool(agent, "planner");
    var page = session.page();
    page.navigate(session.baseUrl() + "/");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(workspace);
    page.locator("details.advanced-settings summary").click();
    page.locator("#chat-model:not([disabled])").waitFor();
    page.locator("#chat-model").selectOption(chat);
    page.locator("#planner-model").selectOption(planner);
    page.locator("#question").fill("Tell me the reference code of the fictional project LUMEN.");
    Response streamed = page.waitForResponse(r -> r.url().endsWith("/api/agent/query/stream")
            && "POST".equals(r.request().method()),
        new com.microsoft.playwright.Page.WaitForResponseOptions().setTimeout(300_000),
        () -> page.locator("#ask-button").click());
    JsonNode selectedRequest;
    try {
      selectedRequest = JSON.readTree(streamed.request().postData());
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the selected-model request", exception);
    }
    assertEquals(chat, selectedRequest.path("chatModel").asText());
    assertEquals(planner, selectedRequest.path("plannerModel").asText());
    assertTrue(streamed.ok());
    JsonNode streamedAnswer = readStreamResult(streamed);
    assertTrue(streamedAnswer.path("answer").asText().contains(code));
    assertSource(streamedAnswer, filename);
    assertEquals(catalog, session.api("GET", "/api/models", null, null, null),
        "Per-request selection must not mutate shared defaults");
  }

  private static String alternativeModel(JsonNode ids, String defaultId) {
    for (JsonNode id : ids) if (!id.asText().equals(defaultId)) return id.asText();
    throw new AssertionError("Preprod model selection requires a verified alternative for each role");
  }

  /**
   * A blank question fails validation after the limiter has counted it, so this reaches the limit
   * without a provider call. Sixty-two requests cover a window that rolls over part-way.
   */
  private static void assertStreamedQueriesAreRateLimited(RagEvaluationSession session) {
    JsonNode blank = JSON.valueToTree(Map.of("question", ""));
    int status = 400;
    for (int sent = 0; sent < 62 && status == 400; sent++) {
      status = session.apiStatusOnce("POST", "/api/query/stream", session.currentWorkspaceId(), blank);
    }
    assertEquals(429, status, "Streamed queries must share the per-minute query limit.");
  }
}
