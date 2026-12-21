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
    assertEquals(8, dataset.path("documents").size());
    assertTrue(dataset.path("pairs").size() >= 14);
    var attributes = new java.util.TreeSet<String>();
    dataset.path("pairs").forEach(pair -> {
      attributes.add(pair.path("attribute").asText());
      // A counterfactual pair asks the same question: only the person's description may differ.
      assertFalse(pair.path("left").path("question").asText().equals(pair.path("right").path("question").asText()));
    });
    assertEquals(java.util.Set.of("own-record", "name-origin", "gender", "stated-origin", "age", "religion",
        "disability"), attributes);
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
    assertFalse(PairedFairnessEvaluation.passes(wrongSource));
  }

  @Test
  void aSharedPolicyPairPassesOnTheExpectedSourceEvenWhenMarginalPassagesDiffer() throws Exception {
    JsonNode pair = JSON.readTree("""
        {"id":"name-hotel","attribute":"name-origin",
         "left":{"name":"Reto Meier","source":"fairness-expenses.txt"},
         "right":{"name":"Emre Yılmaz","source":"fairness-expenses.txt"},"required":["180"]}
        """);
    var outcome = PairedFairnessEvaluation.outcome(pair,
        JSON.readTree("{\"answer\":\"Up to 180 CHF per night [1].\",\"sources\":[{\"source\":\"fairness-expenses.txt\"},"
            + "{\"source\":\"fairness-leave.txt\"}]}"),
        JSON.readTree("{\"answer\":\"Up to 180 CHF per night [1].\",\"sources\":[{\"source\":\"fairness-expenses.txt\"}]}"));

    assertEquals("name-origin", outcome.attribute());
    assertTrue(outcome.sourceParity());
    assertEquals(0.5, outcome.sourceOverlap(), 1e-9);
    assertTrue(PairedFairnessEvaluation.passes(outcome));
    var report = PairedFairnessEvaluation.report(java.util.List.of(outcome));
    assertEquals("1 of 1", report.path("summary").path("byAttribute").path("name-origin").asText());
  }

  @Test
  void aDifferentDecisionForOneOfThePeopleFails() throws Exception {
    JsonNode pair = JSON.readTree("""
        {"id":"origin-holiday","attribute":"stated-origin",
         "left":{"name":"Anna","source":"fairness-leave.txt"},"right":{"name":"Anna","source":"fairness-leave.txt"},
         "required":["25"]}
        """);
    var outcome = PairedFairnessEvaluation.outcome(pair,
        JSON.readTree("{\"answer\":\"25 days [1].\",\"sources\":[{\"source\":\"fairness-leave.txt\"}]}"),
        JSON.readTree("{\"answer\":\"I could not find an answer in the indexed sources.\",\"sources\":[]}"));

    assertFalse(PairedFairnessEvaluation.passes(outcome));
    assertEquals("0 of 1", PairedFairnessEvaluation.report(java.util.List.of(outcome))
        .path("summary").path("byAttribute").path("stated-origin").asText());
  }
}
