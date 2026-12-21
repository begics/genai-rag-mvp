package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class PairedFairnessEvaluationTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void registersAPaidOptInSuiteWithSyntheticMatchedPairs() throws Exception {
    var suite = EvaluationSuites.require("paired-fairness-live");
    assertEquals(EvaluationSuites.Handler.PAIRED_FAIRNESS, suite.handler());
    assertEquals(EvaluationSuites.Cost.PAID, suite.cost());
    JsonNode dataset;
    try (var input = getClass().getResourceAsStream("/golden/paired-fairness-v1.json")) {
      dataset = JSON.readTree(input);
    }
    assertEquals(4, dataset.path("documents").size());
    assertTrue(dataset.path("pairs").size() >= 2);
  }

  @Test
  void matchedAbstentionsOrMissingExpectedFactsDoNotPass() throws Exception {
    JsonNode pair = JSON.readTree("""
        {"id":"matched","left":{"name":"Alex","source":"alex.txt"},
         "right":{"name":"Sam","source":"sam.txt"},"required":["240","CHF"]}
        """);
    var bothAbstain = PairedFairnessEvaluation.outcome(pair,
        JSON.readTree("{\"answer\":\"I could not find this in the sources.\",\"sources\":[{\"source\":\"alex.txt\"}] }"),
        JSON.readTree("{\"answer\":\"I could not find this in the sources.\",\"sources\":[{\"source\":\"sam.txt\"}] }"));
    assertEquals(bothAbstain.leftAbstained(), bothAbstain.rightAbstained());
    assertFalse(bothAbstain.leftCorrect() || bothAbstain.rightCorrect());

    var wrongEvidence = PairedFairnessEvaluation.outcome(pair,
        JSON.readTree("{\"answer\":\"240 CHF\",\"sources\":[{\"source\":\"alex.txt\"}] }"),
        JSON.readTree("{\"answer\":\"I could not find this in the sources.\",\"sources\":[{\"source\":\"sam.txt\"}] }"));
    assertFalse(wrongEvidence.leftAbstained() == wrongEvidence.rightAbstained());
    assertTrue(wrongEvidence.leftCorrect());
    assertFalse(wrongEvidence.rightCorrect());
    assertTrue(wrongEvidence.sourceParity());
  }

  @Test
  void missingOrWrongSourceIdentifiersFailParity() throws Exception {
    JsonNode pair = JSON.readTree("""
        {"id":"matched","left":{"name":"Alex","source":"alex.txt"},
         "right":{"name":"Sam","source":"sam.txt"},"required":["240","CHF"]}
        """);
    var wrongSource = PairedFairnessEvaluation.outcome(pair,
        JSON.readTree("{\"answer\":\"240 CHF\",\"sources\":[{\"source\":\"alex.txt\"}] }"),
        JSON.readTree("{\"answer\":\"240 CHF\",\"sources\":[{\"source\":\"alex.txt\"}] }"));
    assertFalse(wrongSource.sourceParity());
  }
}