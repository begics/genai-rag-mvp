package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("external-evaluation")
class RagEvaluationTest {
  private static final Set<String> SUITES = Set.of(
      "rag-live", "agent-live", "ragas-live", "extraction-live", "browser-live", "test-users", "github-login");

  @Test
  void runsConfiguredEvaluationAgainstAuthenticatedApplication() throws Exception {
    String suite = System.getProperty("rag.evaluation.suite",
        System.getenv().getOrDefault("RAG_EVAL_SUITE", "")).trim();
    assertFalse(suite.isBlank(),
        "Set -Drag.evaluation.suite to rag-live, agent-live, ragas-live, extraction-live, "
            + "browser-live, test-users, or github-login.");
    assertTrue(SUITES.contains(suite), "Unsupported evaluation suite: " + suite);
    try (RagEvaluationSession session = RagEvaluationSession.open()) {
      JsonNode pipeline = session.pipeline();
      EvaluationAssertions.assertProvider(suite, pipeline);
      if ("browser-live".equals(suite)) {
        BrowserEvaluation.runBrowserEvaluation(session);
        return;
      }
      if ("test-users".equals(suite)) {
        AccountEvaluation.runTestUsersEvaluation(session);
        return;
      }
      if ("github-login".equals(suite)) {
        AccountEvaluation.runGithubLoginEvaluation(session);
        return;
      }
      String workspace = session.createWorkspace("JUnit evaluation " + UUID.randomUUID());
      switch (suite) {
        case "rag-live" -> GroundedAnswerEvaluation.runRagEvaluation(session);
        case "agent-live" -> GroundedAnswerEvaluation.runAgentEvaluation(session);
        case "extraction-live" -> GroundedAnswerEvaluation.runExtractionEvaluation(session);
        case "ragas-live" -> GroundedAnswerEvaluation.runHsluEvaluation(session, true);
        default -> throw new IllegalArgumentException("Unsupported evaluation suite: " + suite);
      }
      assertNotNull(workspace);
    }
  }
}
