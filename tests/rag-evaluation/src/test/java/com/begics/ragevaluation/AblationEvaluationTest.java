package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class AblationEvaluationTest {
  @Test
  void registersThePaidOptInSuiteAndKeepsEveryArmOnTheSharedFixture() {
    var suite = EvaluationSuites.require("ablation-live");
    assertEquals(EvaluationSuites.Handler.ABLATION, suite.handler());
    assertEquals(EvaluationSuites.Cost.PAID, suite.cost());
    for (String arm : List.of("A0", "A1", "A2", "A3", "H", "R", "D")) {
      assertEquals("/api/query", AblationEvaluation.endpoint(arm));
    }
    assertEquals("/api/agent/query", AblationEvaluation.endpoint("A4"));
    assertEquals("A1", AblationEvaluation.requireArm(" a1 "));
    assertEquals("ablation-A1-report.json", AblationEvaluation.reportPath("A1").getFileName().toString());
  }

  @Test
  void requiresExplicitSelectionOfAValidArm() {
    assertThrows(IllegalArgumentException.class, () -> AblationEvaluation.requireArm(""));
    assertThrows(IllegalArgumentException.class, () -> AblationEvaluation.requireArm("A5"));
    assertEquals("H", AblationEvaluation.requireArm("h"));
  }

  @Test
  void refusesMissingAndMismatchedDeploymentArms() {
    AblationEvaluation.verifyDeploymentArm("A1", "A1");
    assertThrows(IllegalStateException.class, () -> AblationEvaluation.verifyDeploymentArm("A1", ""));
    assertThrows(IllegalStateException.class, () -> AblationEvaluation.verifyDeploymentArm("A1", "A0"));
  }

  @Test
  void recordsArmRunDatasetsAndLatencyPercentilesWithoutApplyingCorrectiveThresholds() {
    var fast = new CorrectiveEvaluation.Outcome(
        "case-1", "paraphrased-retrieval", false, true, false, null, null, false, null, 250, "answer");
    var slow = new CorrectiveEvaluation.Outcome(
        "case-2", "out-of-corpus", true, true, true, null, null, true, null, 4_000, "I could not find an answer.");

    var report = AblationEvaluation.report("A2", "/api/query", "run-1", List.of(fast, slow));

    assertEquals("A2", report.path("arm").asText());
    assertEquals("run-1", report.path("usageRunId").asText());
    assertEquals(CorrectiveEvaluation.DATASETS.size(), report.path("datasets").size());
    assertEquals("corrective", report.path("datasets").get(0).asText());
    assertEquals(2, report.path("summary").path("questions").asInt());
    assertEquals(2, report.path("summary").path("correct").asInt());
    assertEquals(1, report.path("summary").path("searchedAgain").asInt());
    assertEquals(250, report.path("summary").path("p50Millis").asLong());
    assertEquals(4_000, report.path("summary").path("p95Millis").asLong());
  }
}