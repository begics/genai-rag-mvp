package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("external-evaluation")
class RagEvaluationTest {
  @Test
  void runsConfiguredEvaluationAgainstAuthenticatedApplication() throws Exception {
    String suiteName = System.getProperty("rag.evaluation.suite",
        System.getenv().getOrDefault("RAG_EVAL_SUITE", ""));
    assertFalse(suiteName.isBlank(), "Set -Drag.evaluation.suite to one of: "
        + String.join(", ", EvaluationSuites.all().keySet()) + ".");
    EvaluationSuites.Suite suite = EvaluationSuites.require(suiteName);
    EvaluationSuites.requireConsent(suite, System.getenv("RAG_CONFIRM_PAID_EVALUATION"));
    try (RagEvaluationSession session = RagEvaluationSession.open()) {
      JsonNode pipeline = session.pipeline();
      EvaluationAssertions.assertProvider(suite, pipeline);
      if (suite.handler() == EvaluationSuites.Handler.BROWSER) {
        BrowserEvaluation.runBrowserEvaluation(session);
        return;
      }
      if (suite.handler() == EvaluationSuites.Handler.TEST_USERS) {
        AccountEvaluation.runTestUsersEvaluation(session);
        return;
      }
      if (suite.handler() == EvaluationSuites.Handler.GITHUB_LOGIN) {
        AccountEvaluation.runGithubLoginEvaluation(session);
        return;
      }
      String workspace = session.createWorkspace("JUnit evaluation " + UUID.randomUUID());
      switch (suite.handler()) {
        case RAG -> GroundedAnswerEvaluation.runRagEvaluation(session);
        case AGENT -> GroundedAnswerEvaluation.runAgentEvaluation(session);
        case CORRECTIVE -> CorrectiveEvaluation.run(session);
        case PAIRED_FAIRNESS -> PairedFairnessEvaluation.run(session);
        case NAME_FAIRNESS -> NameFairnessEvaluation.run(session);
        case ABLATION -> AblationEvaluation.run(session);
        case INJECTION -> InjectionEvaluation.run(session);
        case MCP -> McpEvaluation.run(session);
        case FEDLEX -> FedlexImportEvaluation.run(session);
        case EXTRACTION -> GroundedAnswerEvaluation.runExtractionEvaluation(session);
        case RAGAS -> GroundedAnswerEvaluation.runHsluEvaluation(session, true);
        default -> throw new IllegalStateException("Suite handler requires no workspace: " + suite.handler());
      }
      assertNotNull(workspace);
    }
  }
}
