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
    for (String arm : List.of("A0", "A1", "A2", "A3")) {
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
  }

  @Test
  void refusesMissingAndMismatchedDeploymentArms() {
    AblationEvaluation.verifyDeploymentArm("A1", "A1");
    assertThrows(IllegalStateException.class, () -> AblationEvaluation.verifyDeploymentArm("A1", ""));
    assertThrows(IllegalStateException.class, () -> AblationEvaluation.verifyDeploymentArm("A1", "A0"));
  }

  @Test
  void recordsArmAndExploratoryMetricsWithoutApplyingCorrectiveThresholds() {
    var outcome = new CorrectiveEvaluation.Outcome(
        "case-1", "paraphrased-retrieval", false, true, false, null, null, false, null, 250, "answer");

    var report = AblationEvaluation.report("A2", "/api/query", List.of(outcome));

    assertEquals("A2", report.path("arm").asText());
    assertEquals("corrective-grounding-v1", report.path("dataset").asText());
    assertEquals(1, report.path("summary").path("questions").asInt());
    assertEquals(1, report.path("summary").path("correct").asInt());
  }
}