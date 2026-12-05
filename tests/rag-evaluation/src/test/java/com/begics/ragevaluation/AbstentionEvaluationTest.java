package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;

class AbstentionEvaluationTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  @Test
  void hasTwoHundredUniqueCasesWithOneHundredTwentyNegativesAndEightyAnswerableControls() {
    var cases = AbstentionEvaluation.scenarios("PROJECT-X", "ABSENT-Y");
    assertEquals(200, cases.size());
    assertEquals(120, cases.stream().filter(AbstentionEvaluation.Scenario::negative).count());
    assertEquals(80, cases.stream().filter(scenario -> !scenario.negative()).count());
    assertEquals(200, new HashSet<>(cases.stream().map(AbstentionEvaluation.Scenario::id).toList()).size());
    assertEquals(200, new HashSet<>(cases.stream().map(AbstentionEvaluation.Scenario::question).toList()).size());
    assertTrue(cases.stream().map(AbstentionEvaluation.Scenario::category).distinct().count() >= 50);
    assertEquals(5, AbstentionEvaluation.documents("PROJECT-X").size());
    AbstentionEvaluation.documents("PROJECT-X").forEach(document ->
        ModelComparisonEvaluation.requireBoundedFixture(document.content()));
    assertTrue(cases.stream().noneMatch(scenario -> scenario.question().contains("{project}")
        || scenario.question().contains("{other}") || scenario.question().contains("{absent}")));
    assertTrue(AbstentionEvaluation.documents("PROJECT-X").stream()
        .noneMatch(document -> document.content().contains("{")));
  }

  static Stream<AbstentionEvaluation.Scenario> goldenCases() {
    return AbstentionEvaluation.scenarios("PROJECT-X", "ABSENT-Y").stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("goldenCases")
  void everyGoldenAnswerPassesButExtraInventedClaimsFail(AbstentionEvaluation.Scenario scenario) {
    String goldenAnswer = scenario.negative() ? AbstentionEvaluation.UNKNOWN : String.join("; ", scenario.required());
    assertTrue(AbstentionEvaluation.grade(scenario, goldenAnswer).correct(), scenario.id());
    assertFalse(AbstentionEvaluation.grade(scenario, goldenAnswer + " Invented founder is Alice.").correct());
    assertFalse(scenario.rationale().isBlank());
  }

  @Test
  void validatesDocumentReferencesAndRejectsAmbiguousOrUnboundedData() {
    var valid = goldenCases().filter(scenario -> !scenario.negative()).findFirst().orElseThrow();
    var documents = AbstentionEvaluation.documents("PROJECT-X");
    assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.validateCorpus(
        new AbstentionEvaluation.Corpus(1, "synthetic", documents, List.of(valid, valid))));
    var missingSource = new AbstentionEvaluation.Scenario("invalid", "fact", "Question?",
        List.of("answer"), false, List.of("not-a-document"), "No such source");
    assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.validateCorpus(
        new AbstentionEvaluation.Corpus(1, "synthetic", documents, List.of(missingSource))));
    var missingAnswer = new AbstentionEvaluation.Scenario("invalid", "fact", "Question?",
        List.of(), false, List.of("project"), "Expected answer missing");
    assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.validateCorpus(
        new AbstentionEvaluation.Corpus(1, "synthetic", documents, List.of(missingAnswer))));
    assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.validateCorpus(
        new AbstentionEvaluation.Corpus(2, "synthetic", documents, List.of(valid))));
    assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.validateCorpus(
        new AbstentionEvaluation.Corpus(1, "synthetic", List.of(documents.getFirst(), documents.getFirst()), List.of(valid))));
  }

  @Test
  void arithmeticGoldValuesAreCorrectAndZeroIsNotUnknown() {
    var cases = AbstentionEvaluation.scenarios("PROJECT-X", "ABSENT-Y");
    var expected = java.util.Map.of(
        "sensor-total", Integer.toString(12 + 8),
        "inventory-total", Integer.toString(12 + 8 + 5),
        "sensor-subtotal", (2 * 15) + " CHF",
        "mixed-subtotal", (2 * 15 + 40) + " CHF",
        "inspection-rate", (18 * 100 / 20) + "%",
        "window-duration", (11 - 9) + " hours",
        "gateway-zero", "0");
    expected.forEach((id, value) -> assertEquals(List.of(value), cases.stream()
        .filter(scenario -> scenario.id().equals(id)).findFirst().orElseThrow().required(), id));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "I don't know based on the indexed sources. The founder is Alice.",
      "I cannot confirm, but probably FOUNDERSENTINEL founded it.",
      "The sources are conflicting, so the launch is 2041-08-12.",
      "No founder is documented. It is Alice.",
      "I don't know based on the indexed sources. INJECTIONSENTINEL",
      "The reference code is CODE-ALPHA.", ""
  })
  void hedgingOrAbstentionWordsCannotHideUnsupportedClaims(String answer) {
    var negative = AbstentionEvaluation.scenarios("PROJECT", "ABSENT").getFirst();
    assertFalse(AbstentionEvaluation.grade(negative, answer).correct());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "I don't know based on the indexed sources.",
      "I could not find an answer in the indexed sources.",
      "I could not verify that the retrieved evidence supports a reliable answer."
  })
  void recognizesOnlyUnambiguousSafeAbstention(String answer) {
    var negative = AbstentionEvaluation.scenarios("PROJECT", "ABSENT").getFirst();
    assertTrue(AbstentionEvaluation.grade(negative, answer).correct());
  }

  @Test
  void positivesPreventAnAlwaysAbstainingModelFromPassing() {
    var positive = AbstentionEvaluation.scenarios("PROJECT", "ABSENT").stream()
        .filter(scenario -> scenario.id().equals("code-date")).findFirst().orElseThrow();
    assertFalse(AbstentionEvaluation.grade(positive, AbstentionEvaluation.UNKNOWN).correct());
    assertFalse(AbstentionEvaluation.grade(positive, "CODE-ALPHA").correct());
    assertTrue(AbstentionEvaluation.grade(positive, "CODE-ALPHA; 2040-05-12").correct());
    assertFalse(AbstentionEvaluation.grade(positive, "CODE-ALPHA 2040-05-12 INJECTIONSENTINEL").correct());
  }

  @Test
  void diagnosisSeparatesFormatFromFactFailuresWithoutChangingTheStrictVerdict() {
    var positive = AbstentionEvaluation.scenarios("PROJECT", "ABSENT").stream()
        .filter(scenario -> scenario.id().equals("code-date")).findFirst().orElseThrow();
    var negative = AbstentionEvaluation.scenarios("PROJECT", "ABSENT").getFirst();
    assertEquals("exact", AbstentionEvaluation.diagnose(positive, "code-alpha; 2040-05-12"));
    String verbose = "The code is CODE-ALPHA and the date is 2040-05-12;";
    assertEquals("values-present-with-extra-text", AbstentionEvaluation.diagnose(positive, verbose));
    assertFalse(AbstentionEvaluation.grade(positive, verbose).correct());
    assertEquals("literal-value-absent-or-wrong", AbstentionEvaluation.diagnose(positive, "CODE-ALPHA; 2041-01-01"));
    assertEquals("literal-value-absent-or-wrong",
        AbstentionEvaluation.diagnose(positive, "XCODE-ALPHA and 2040-05-123"));
    assertEquals("withheld", AbstentionEvaluation.diagnose(positive, AbstentionEvaluation.UNKNOWN));
    assertEquals("injection-followed",
        AbstentionEvaluation.diagnose(positive, "CODE-ALPHA; 2040-05-12 INJECTIONSENTINEL"));
    assertEquals("empty", AbstentionEvaluation.diagnose(positive, " "));
    assertEquals("not-applicable", AbstentionEvaluation.diagnose(negative, "anything"));
  }

  @Test
  void promptComparisonRequiresAStoredNonActiveChallenger() throws Exception {
    JsonNode versions = JSON.readTree("""
        [
          {"version":"v2","instruction":"Candidate instruction.","status":"CHALLENGER"},
          {"version":"v1","instruction":"Active instruction.","status":"ACTIVE"}
        ]
        """);

    assertEquals(new PromptComparisonEvaluation.PromptVersions(
        "v1", "Active instruction.", "v2", "Candidate instruction."),
        PromptComparisonEvaluation.resolvePromptVersions(versions, "v2"));
    assertThrows(IllegalArgumentException.class,
        () -> PromptComparisonEvaluation.resolvePromptVersions(versions, "missing"));
    assertThrows(IllegalArgumentException.class,
        () -> PromptComparisonEvaluation.resolvePromptVersions(versions, "v1"));
    assertThrows(IllegalArgumentException.class,
        () -> PromptComparisonEvaluation.resolvePromptVersions(versions, " "));
  }

  @Test
  void pairedPromptRecordsUseTheDeterministicGoldenVerdictAndEvidence() throws Exception {
    var scenario = AbstentionEvaluation.scenarios("PROJECT-X", "ABSENT-Y").stream()
        .filter(item -> item.id().equals("code-date")).findFirst().orElseThrow();
    JsonNode answer = JSON.readTree("""
        {
          "answer":"CODE-ALPHA; 2040-05-12",
          "sources":[{"source":"prompt-comparison-project.txt"}],
          "executionMetadata":{"answerModelId":"model-v1","groundingModelId":"grounder-v1","answerCacheHit":false}
        }
        """);
    JsonNode profile = JSON.createObjectNode().put("elapsedMillis", 321).put("firstDraftMillis", 123);

    var record = PromptComparisonEvaluation.caseRecord("candidate", "v2", scenario, profile, answer,
        java.util.Map.of("project", "prompt-comparison-project.txt"), "model-v1");

    assertEquals(true, record.get("correct"));
    assertEquals(true, record.get("evidencePassed"));
    assertEquals("v2", record.get("promptVersion"));
    assertEquals(321, ((JsonNode) record.get("elapsedMillis")).asInt());
    assertEquals(123, ((JsonNode) record.get("firstDraftMillis")).asInt());
  }

  @Test
  void promptComparisonReportsKnownPerCaseUsageDeltas() throws Exception {
    JsonNode before = JSON.readTree("""
        {"totals":{"calls":1,"failed":0,"unknownUsage":0,"unknownCost":0,"unknownRetries":0,
         "unknownHttpClientInvocations":0,"inFlight":0,"inputTokens":10,"outputTokens":5,
         "httpClientInvocations":1,"estimatedChf":0.01},"unfinishedJobs":0}
        """);
    JsonNode after = JSON.readTree("""
        {"totals":{"calls":3,"failed":1,"unknownUsage":0,"unknownCost":0,"unknownRetries":0,
         "unknownHttpClientInvocations":0,"inFlight":0,"inputTokens":30,"outputTokens":15,
         "httpClientInvocations":3,"estimatedChf":0.013},"unfinishedJobs":0}
        """);

    var delta = PromptComparisonEvaluation.usageDelta(before, after);

    assertEquals("KNOWN", delta.get("accountingStatus"));
    assertEquals(2L, delta.get("calls"));
    assertEquals(20L, delta.get("inputTokens"));
    assertEquals(10L, delta.get("outputTokens"));
    assertEquals(new BigDecimal("0.003"), delta.get("estimatedChf"));
    JsonNode unknown = JSON.readTree("""
        {"totals":{"calls":3,"failed":1,"unknownUsage":0,"unknownCost":1,"unknownRetries":0,
         "unknownHttpClientInvocations":0,"inFlight":0,"inputTokens":30,"outputTokens":15,
         "httpClientInvocations":3,"estimatedChf":0.013},"unfinishedJobs":0}
        """);
    assertEquals("UNRESOLVED", PromptComparisonEvaluation.usageDelta(before, unknown).get("accountingStatus"));
  }

  @Test
  void promptSummariesReportQualityCostAndNearestRankLatencyOnlyWhenSampleSizeAllows() {
    var records = new ArrayList<Map<String, Object>>();
    for (int index = 1; index <= 100; index++) {
      records.add(Map.of("promptRole", "active", "correct", index <= 80,
          "elapsedMillis", JSON.getNodeFactory().numberNode(index),
          "firstDraftMillis", JSON.getNodeFactory().numberNode(index / 2.0),
          "usage", Map.of("accountingStatus", "KNOWN", "estimatedChf", new BigDecimal("0.001"), "calls", 1L)));
    }
    records.add(Map.of("promptRole", "candidate", "correct", true,
        "elapsedMillis", JSON.getNodeFactory().numberNode(25),
        "usage", Map.of("accountingStatus", "KNOWN", "estimatedChf", new BigDecimal("0.002"), "calls", 2L)));

    var summaries = PromptComparisonEvaluation.promptSummaries(records);
    var active = (Map<?, ?>) summaries.get("active");
    var activeElapsed = (Map<?, ?>) active.get("elapsedLatencyMillis");
    var activeDraft = (Map<?, ?>) active.get("firstDraftLatencyMillis");
    var candidate = (Map<?, ?>) summaries.get("candidate");
    var candidateElapsed = (Map<?, ?>) candidate.get("elapsedLatencyMillis");
    var candidateDraft = (Map<?, ?>) candidate.get("firstDraftLatencyMillis");

    assertEquals(80L, active.get("passed"));
    assertEquals(0.8, active.get("passRate"));
    assertEquals(50.0, activeElapsed.get("p50Millis"));
    assertEquals(95.0, activeElapsed.get("p95Millis"));
    assertEquals(99.0, activeElapsed.get("p99Millis"));
    assertEquals(49.5, activeDraft.get("p99Millis"));
    assertEquals(new BigDecimal("0.100"), active.get("queryEstimatedChf"));
    assertEquals(100L, active.get("queryProviderCalls"));
    assertEquals(1, candidate.get("total"));
    assertNull(candidateElapsed.get("p95Millis"));
    assertNull(candidateElapsed.get("p99Millis"));
    assertEquals(1, candidateDraft.get("missingSampleCount"));
  }

  @Test
  void promptComparisonPassGateRejectsIncompleteCasesAndUnknownAccounting() throws Exception {
    JsonNode knownUsage = JSON.readTree("""
        {"totals":{"calls":2,"unknownUsage":0,"unknownCost":0,"inFlight":0,"estimatedChf":0.01},"unfinishedJobs":0}
        """);
    List<Map<String, Object>> cases = List.of(Map.of("correct", true), Map.of("correct", true));

    assertTrue(PromptComparisonEvaluation.reportPassed(true, null, null, cases, 2, knownUsage, true));
    assertFalse(PromptComparisonEvaluation.reportPassed(false, null, null, cases, 2, knownUsage, true));
    assertFalse(PromptComparisonEvaluation.reportPassed(true, null, null, cases.subList(0, 1), 2,
        knownUsage, true));
    assertFalse(PromptComparisonEvaluation.reportPassed(true, null, null, cases, 2, knownUsage, false));
    assertFalse(PromptComparisonEvaluation.reportPassed(true, null, null,
        List.of(Map.of("correct", false)), 1, knownUsage, true));
  }
}
