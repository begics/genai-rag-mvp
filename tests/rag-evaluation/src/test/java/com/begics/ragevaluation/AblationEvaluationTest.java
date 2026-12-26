package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    assertEquals("ablation-A1-report.json", AblationEvaluation.reportPath("A1", "").getFileName().toString());
    assertEquals("ablation-D-r2-report.json", AblationEvaluation.reportPath("d", "2").getFileName().toString());
    assertThrows(IllegalArgumentException.class, () -> AblationEvaluation.runLabel("../x"));
  }

  @Test
  void theGroundingSetRunsOnItsOwnWithTheSameRenderedQuestionsForEveryArm() {
    assertEquals("hard", AblationEvaluation.requireSet(""));
    assertEquals("hard", AblationEvaluation.requireSet(null));
    assertEquals("grounding", AblationEvaluation.requireSet(" Grounding "));
    assertThrows(IllegalArgumentException.class, () -> AblationEvaluation.requireSet("all"));
    // Its reports go to their own folder, so the comparison never mixes the two sets.
    assertEquals(java.nio.file.Path.of("target", "ablation-grounding", "ablation-A0-r3-report.json"),
        AblationEvaluation.reportPath("A0", "3", "grounding"));
    assertEquals(AblationEvaluation.reportPath("A0", "3"), AblationEvaluation.reportPath("A0", "3", "hard"));

    var cases = AblationEvaluation.groundingCases();
    assertEquals(200, cases.size());
    assertEquals(cases, AblationEvaluation.groundingCases(), "every arm must get identical questions");
    for (JsonNode item : cases) {
      String question = item.path("question").asText();
      assertFalse(question.matches("(?s).*\\{(project|other|absent)}.*"),
          item.path("id").asText() + " still has a placeholder: " + question);
      assertTrue(item.has("required") && item.has("negative") && item.has("category"));
    }
    var documents = AblationEvaluation.groundingDocuments();
    assertEquals(5, documents.size());
    documents.values().forEach(text -> assertFalse(text.contains("{project}")));
    assertTrue(documents.values().stream().anyMatch(text -> text.contains(AblationEvaluation.GROUNDING_PROJECT)));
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
    var grounding = AblationEvaluation.report("A2", "/api/query", "run-1", List.of(fast, slow), "grounding");
    assertEquals("grounding", grounding.path("set").asText());
    assertEquals(List.of("grounding"), grounding.path("datasets").valueStream().map(JsonNode::asText).toList());
    assertEquals("hard", report.path("set").asText());

    assertEquals("A2", report.path("arm").asText());
    assertEquals("run-1", report.path("usageRunId").asText());
    assertEquals(AblationEvaluation.DATASETS.size(), report.path("datasets").size());
    assertEquals("corrective", report.path("datasets").get(0).asText());
    assertEquals(2, report.path("summary").path("questions").asInt());
    assertEquals(2, report.path("summary").path("correct").asInt());
    assertEquals(1, report.path("summary").path("searchedAgain").asInt());
    assertEquals(250, report.path("summary").path("p50Millis").asLong());
    assertEquals(4_000, report.path("summary").path("p95Millis").asLong());
  }

  @Test
  void aRunCanRepeatSelectedCases() throws Exception {
    var json = new ObjectMapper();
    var cases = java.util.List.of(json.readTree("{\"id\":\"hard-version-a\"}"), json.readTree("{\"id\":\"other\"}"));
    assertEquals(cases, AblationEvaluation.select(cases, "", "1"));
    assertEquals(java.util.List.of(cases.getFirst(), cases.getFirst()),
        AblationEvaluation.select(cases, "hard-version.*", "2"));
    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
        () -> AblationEvaluation.select(cases, "none", "1"));
    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
        () -> AblationEvaluation.select(cases, "", "0"));
  }

  @Test
  void theHardSetIsAskedByTheAblationOnlyAndEveryCaseCanBeScoredFairly() throws Exception {
    assertTrue(AblationEvaluation.DATASETS.containsAll(CorrectiveEvaluation.DATASETS));
    assertTrue(AblationEvaluation.DATASETS.contains("ablation-hard-grounding-v1.json"));
    assertFalse(CorrectiveEvaluation.DATASETS.contains("ablation-hard-grounding-v1.json"),
        "The hard set must not change the corrective-live pass mark.");
    JsonNode dataset;
    try (var input = getClass().getResourceAsStream("/golden/ablation-hard-grounding-v1.json")) {
      dataset = new ObjectMapper().readTree(input);
    }
    Map<String, String> documents = new HashMap<>();
    dataset.get("documents").forEach(d -> documents.put(d.get("id").asText(),
        d.get("content").asText().toLowerCase(Locale.ROOT)));
    String corpus = String.join(" ", documents.values());
    var ids = new HashSet<String>();
    int negatives = 0;
    for (JsonNode item : dataset.get("cases")) {
      String id = item.get("id").asText();
      assertTrue(ids.add(id), "Duplicate case id " + id);
      String question = item.get("question").asText().toLowerCase(Locale.ROOT);
      if (item.get("negative").asBoolean()) {
        negatives++;
        assertTrue(item.get("required").isEmpty() && item.get("evidence").isEmpty(), id);
        continue;
      }
      assertFalse(item.get("required").isEmpty(), id + " needs required values");
      for (JsonNode evidence : item.get("evidence")) {
        assertTrue(documents.containsKey(evidence.asText()), id + " names unknown evidence " + evidence);
      }
      for (JsonNode required : item.get("required")) {
        String value = required.asText().toLowerCase(Locale.ROOT);
        // A value the question already contains would be scored correct for any answer that repeats the question.
        assertFalse(question.contains(value), id + ": required '" + value + "' is in the question");
        if (!"derived-value".equals(item.get("category").asText())) {
          assertTrue(item.get("evidence").valueStream()
              .anyMatch(evidence -> documents.get(evidence.asText()).contains(value)),
              id + ": required '" + value + "' is in none of its evidence documents");
        }
      }
    }
    assertTrue(negatives >= 3, "The hard set needs near-miss questions that must be refused");
    // The version-conflict cases can be run with the older policy marked as replaced (RAG_EVALUATION_MARK_VERSIONS).
    assertEquals("remote-policy-v3", dataset.get("documents").valueStream()
        .filter(d -> d.get("id").asText().equals("remote-policy-v4")).findFirst().orElseThrow()
        .path("replaces").asText());
    // The near misses are really uncovered.
    assertFalse(corpus.contains("co-working") || corpus.contains("cf-12"));
    // All ablation datasets share one workspace: a first draft with a travel policy changed the answers of the
    // multilingual and hard-retrieval cases about hotels, trains and receipts.
    for (String topic : List.of("hotel", "train", "bahn", "receipt", "travel", "phone")) {
      assertFalse(corpus.contains(topic), "The hard set must not cover '" + topic + "', which other datasets ask about");
    }
    // The deep answer comes after its near-identical distractor, several thousand characters in.
    String minutes = documents.get("minutes-2026-03");
    assertTrue(minutes.indexOf("c-wing freezer") < minutes.indexOf("kryotec") && minutes.indexOf("kryotec") > 6_000);
  }
}
