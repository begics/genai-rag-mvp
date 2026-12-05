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
      "rag", "rag-local", "rag-live", "agent", "agent-local", "agent-live",
      "hslu", "hslu-local", "hslu-live", "ragas", "ragas-local", "preprod-smoke", "preprod-models",
      "preprod-model-comparison", "preprod-abstention", "preprod-pdf-abstention", "preprod-hslu-cas",
      "preprod-hslu-live-smoke", "preprod-reviewed-sources", "preprod-p99", "preprod-prompt-comparison",
      "local-model-browser", "ollama-context", "extraction-local", "extraction-live", "browser-live",
      "test-users", "github-login");

  @Test
  void runsConfiguredEvaluationAgainstAuthenticatedApplication() throws Exception {
    String suite = System.getProperty("rag.evaluation.suite",
        System.getenv().getOrDefault("RAG_EVAL_SUITE", "")).trim();
    assertFalse(suite.isBlank(),
        "Set -Drag.evaluation.suite to rag-local, rag-live, agent-local, agent-live, hslu-local, "
            + "hslu-live, ragas-local, preprod-smoke, local-model-browser, ollama-context, "
            + "extraction-local, extraction-live, browser-live, test-users, or github-login.");
    assertTrue(SUITES.contains(suite), "Unsupported evaluation suite: " + suite);
    if (Set.of("preprod-abstention", "preprod-pdf-abstention", "preprod-hslu-cas", "preprod-prompt-comparison",
        "preprod-hslu-live-smoke", "preprod-reviewed-sources").contains(suite)) {
      AbstentionEvaluation.goldenBudget(System.getenv());
    }
    if ("preprod-hslu-live-smoke".equals(suite)) {
      assertEquals("preprod_test", System.getenv("RAG_EVAL_TARGET"),
          "Live HSLU smoke requires explicit preprod_test target before authentication.");
    }
    P99Evaluation.Config p99 = "preprod-p99".equals(suite) ? P99Evaluation.config(System.getenv()) : null;
    var pdfCorpus = "preprod-pdf-abstention".equals(suite)
        ? DojPdfGoldenCorpus.corpus(DojPdfGoldenCorpus.load()) : null;
    var hsluCorpus = "preprod-hslu-cas".equals(suite)
        ? HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load()) : null;
    var liveSmokeCorpus = "preprod-hslu-live-smoke".equals(suite)
        ? HsluCasGoldenCorpus.liveSmokeCorpus(HsluCasGoldenCorpus.load()) : null;
    var reviewedCorpus = "preprod-reviewed-sources".equals(suite)
        ? ReviewedSourceCorpus.load(System.getenv("RAG_REVIEWED_GOLDEN_FILE")) : null;
    try (RagEvaluationSession session = RagEvaluationSession.open()) {
      JsonNode pipeline = session.pipeline();
      EvaluationAssertions.assertProvider(suite, pipeline);
      if ("ollama-context".equals(suite)) {
        BrowserEvaluation.runOllamaContextBrowserEvaluation(session, pipeline);
        return;
      }
      if ("local-model-browser".equals(suite)) {
        assertEquals("Local Apple MLX Whisper", pipeline.path("transcriptionService").asText(),
            "The browser workflow requires local MLX Whisper routing.");
        BrowserEvaluation.runBrowserEvaluation(session);
        return;
      }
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
        case "rag", "rag-local", "rag-live" -> GroundedAnswerEvaluation.runRagEvaluation(session);
        case "agent", "agent-local", "agent-live" -> GroundedAnswerEvaluation.runAgentEvaluation(session);
        case "extraction-local", "extraction-live" -> GroundedAnswerEvaluation.runExtractionEvaluation(session);
        case "hslu", "hslu-local", "hslu-live" -> GroundedAnswerEvaluation.runHsluEvaluation(session, false);
        case "ragas", "ragas-local" -> GroundedAnswerEvaluation.runHsluEvaluation(session, true);
        case "preprod-smoke" -> PreprodSmokeEvaluation.runPreproductionSmoke(session, pipeline);
        case "preprod-models" -> PreprodSmokeEvaluation.runPreproductionModelSelection(session);
        case "preprod-model-comparison" -> new ModelComparisonEvaluation(session).run();
        case "preprod-abstention" -> new AbstentionEvaluation().run(session);
        case "preprod-pdf-abstention" -> new AbstentionEvaluation().run(session, pdfCorpus);
        case "preprod-hslu-cas" -> new AbstentionEvaluation().run(session, hsluCorpus);
        case "preprod-hslu-live-smoke" -> new AbstentionEvaluation().run(session, liveSmokeCorpus, true);
        case "preprod-reviewed-sources" ->
            new AbstentionEvaluation(ReviewedSourceCorpus.MAX_FIXTURE_CHARS).run(session, reviewedCorpus);
        case "preprod-prompt-comparison" -> new PromptComparisonEvaluation(session).run(
            System.getProperty("rag.evaluation.prompt-version", System.getenv("RAG_EVAL_PROMPT_VERSION")));
        case "preprod-p99" -> P99Evaluation.run(session, p99);
        default -> throw new IllegalArgumentException("Unsupported evaluation suite: " + suite);
      }
      assertNotNull(workspace);
    }
  }
}
