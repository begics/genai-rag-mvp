package com.begics.ragevaluation;

import static com.begics.ragevaluation.EvaluationAssertions.assertCompletedTool;
import static com.begics.ragevaluation.EvaluationAssertions.assertSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Bounded preprod smoke and deployment-fixed model verification suites. */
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

  static void runPreproductionFixedModels(RagEvaluationSession session, JsonNode pipeline) {
    String chat = pipeline.path("chatModel").asText();
    if (chat.isBlank()) throw new AssertionError("Preprod answer model is not deployment-configured");
    String filename = "fixed-models-" + UUID.randomUUID() + ".txt";
    String code = "MODEL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    session.uploadAndIndex(new RagEvaluationSession.Upload(filename, "text/plain",
        ("Synthetic data only. Project LUMEN reference code is " + code + ".").getBytes(StandardCharsets.UTF_8)));
    JsonNode direct = session.query("What is the fictional LUMEN reference code?");
    assertTrue(direct.path("answer").asText().contains(code));
    assertEquals(chat, direct.path("executionMetadata").path("answerModelId").asText());
    assertSource(direct, filename);
    JsonNode agent = session.query("/api/agent/query", "Find the reference code for fictional LUMEN.");
    assertTrue(agent.path("answer").asText().contains(code));
    assertEquals(chat, agent.path("executionMetadata").path("answerModelId").asText());
    assertFalse(agent.path("executionMetadata").path("plannerModelId").asText().isBlank());
    assertSource(agent, filename);
    assertCompletedTool(agent, "planner");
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
