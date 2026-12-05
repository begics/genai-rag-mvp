package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GoldenOperationsTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  private static ObjectNode usage() throws IOException {
    return (ObjectNode) JSON.readTree("""
        {"totals":{"calls":2,"unknownUsage":0,"unknownCost":0,"inFlight":0,"estimatedChf":0.0123},
         "unfinishedJobs":0}
        """);
  }

  @Test
  void liveEvidenceRequiresMeasuredCallsAndUncachedPositivesFromEveryModel() throws IOException {
    var positive = HsluCasGoldenCorpus.liveSmokeCorpus(HsluCasGoldenCorpus.load()).cases().getFirst();
    var answer = JSON.createObjectNode();
    answer.putObject("executionMetadata").put("answerModelId", "model-a")
        .put("groundingModelId", "verifier").put("answerCacheHit", false);
    java.util.Map<String, Object> generated = java.util.Map.of("requestedModel", "model-a",
        "scenario", positive, "invocation", "generated", "answer", answer);
    assertTrue(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of("model-a"), usage()));
    assertFalse(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of("model-a", "model-b"), usage()));
    assertFalse(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of(), usage()));
    var empty = usage();
    ((ObjectNode) empty.path("totals")).put("calls", 0);
    assertFalse(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of("model-a"), empty));
    assertFalse(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of("model-a"), JSON.createObjectNode()));
    ((ObjectNode) answer.path("executionMetadata")).put("answerCacheHit", true);
    assertFalse(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of("model-a"), usage()));
    ((ObjectNode) answer.path("executionMetadata")).put("answerCacheHit", false).put("answerModelId", "model-b");
    assertFalse(AbstentionEvaluation.hasLiveEvidence(List.of(generated), List.of("model-a"), usage()));
  }

  @Test
  void positiveControlsRequireActualAnswerAndVerifierModelProvenance() throws IOException {
    var positive = HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load()).cases().stream()
        .filter(scenario -> !scenario.negative()).findFirst().orElseThrow();
    var response = JSON.createObjectNode();
    assertFalse(AbstentionEvaluation.hasModelProvenance(positive, response, "model-a"));
    response.putObject("executionMetadata").put("answerModelId", "model-a")
        .put("groundingModelId", "verifier").put("answerCacheHit", false);
    assertTrue(AbstentionEvaluation.hasModelProvenance(positive, response, "model-a"));
    assertFalse(AbstentionEvaluation.hasModelProvenance(positive, response, "model-b"));
    ((ObjectNode) response.path("executionMetadata")).put("groundingModelId", "");
    assertFalse(AbstentionEvaluation.hasModelProvenance(positive, response, "model-a"));
  }

  @Test
  void retrievalOnlyAbstentionCanHaveNoModelButCannotHaveWrongModelMetadata() throws IOException {
    var negative = HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load()).cases().stream()
        .filter(AbstentionEvaluation.Scenario::negative).findFirst().orElseThrow();
    var response = JSON.createObjectNode();
    assertTrue(AbstentionEvaluation.hasModelProvenance(negative, response, "model-a"));
    response.putObject("executionMetadata").put("answerModelId", "model-b")
        .put("groundingModelId", "verifier").put("answerCacheHit", false);
    assertFalse(AbstentionEvaluation.hasModelProvenance(negative, response, "model-a"));
  }

  @Test
  void missingCacheInvocationFlagIsNotValidModelProvenance() throws IOException {
    var scenario = HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load()).cases().getFirst();
    var response = JSON.createObjectNode();
    response.putObject("executionMetadata").put("answerModelId", "model-a").put("groundingModelId", "verifier");
    assertFalse(AbstentionEvaluation.hasModelProvenance(scenario, response, "model-a"));
  }

  @Test
  void validatesExplicitGoldenBudgetAndKeepsExistingComparisonDefault() throws IOException {
    assertEquals(new java.math.BigDecimal("0.05"), AbstentionEvaluation.goldenBudget(java.util.Map.of()));
    var limit = AbstentionEvaluation.goldenBudget(java.util.Map.of("RAG_GOLDEN_MAX_CHF", "1.25"));
    assertEquals(new java.math.BigDecimal("1.25"), limit);
    for (String invalid : List.of("", "0", "-1", "unknown")) {
      assertThrows(IllegalArgumentException.class,
          () -> AbstentionEvaluation.goldenBudget(java.util.Map.of("RAG_GOLDEN_MAX_CHF", invalid)));
    }
    var report = usage();
    ((ObjectNode) report.path("totals")).put("estimatedChf", 0.1);
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.requireKnownBudget(report));
    assertDoesNotThrow(() -> ModelComparisonEvaluation.requireKnownBudget(report, limit));
    ((ObjectNode) report.path("totals")).put("estimatedChf", 1.25);
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.requireKnownBudget(report, limit));
  }

  @Test
  void hashesExactConsumedDatasetAndDetectsFactChanges() throws IOException {
    var original = HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load());
    assertEquals(AbstentionEvaluation.datasetDigest(original), AbstentionEvaluation.datasetDigest(original));
    assertTrue(AbstentionEvaluation.datasetDigest(original).matches("[a-f0-9]{64}"));
    var changed = new AbstentionEvaluation.Corpus(original.version(), original.description() + " changed",
        original.documents(), original.cases());
    assertNotEquals(AbstentionEvaluation.datasetDigest(original), AbstentionEvaluation.datasetDigest(changed));
    assertNotEquals(AbstentionEvaluation.datasetDigest(original),
        AbstentionEvaluation.datasetDigest(DojPdfGoldenCorpus.corpus(DojPdfGoldenCorpus.load())));
  }

  @Test
  void reportsKnownMeasuredEstimateAndNotAnInvoice() throws IOException {
    var result = AbstentionEvaluation.costSummary(usage(), true);
    assertEquals("KNOWN", result.path("accountingStatus").asText());
    assertEquals("0.0123", result.path("estimatedChf").asText());
    assertEquals("provider-usage-estimate-not-invoice", result.path("basis").asText());
    assertEquals("CHF", result.path("currency").asText());
  }

  @ParameterizedTest
  @ValueSource(strings = {"unknownUsage", "unknownCost", "inFlight"})
  void refusesToDescribeIncompleteAccountingAsKnown(String field) throws IOException {
    var report = usage();
    ((ObjectNode) report.path("totals")).put(field, 1);
    assertEquals("UNRESOLVED", AbstentionEvaluation.costSummary(report, true).path("accountingStatus").asText());
  }

  @Test
  void finalRefreshFailureAndUnfinishedJobsCannotLookLikeZeroCost() throws IOException {
    assertEquals("UNRESOLVED", AbstentionEvaluation.costSummary(usage(), false).path("accountingStatus").asText());
    var pending = usage().put("unfinishedJobs", 1);
    assertEquals("UNRESOLVED", AbstentionEvaluation.costSummary(pending, true).path("accountingStatus").asText());
    var missing = AbstentionEvaluation.costSummary(JSON.createObjectNode(), true);
    assertEquals("UNRESOLVED", missing.path("accountingStatus").asText());
    assertFalse(missing.has("estimatedChf"));
  }

  @Test
  void unknownNegativeOrNonNumericCostIsNotAValidEstimate() throws IOException {
    for (var cost : List.of(JSON.nullNode(), JSON.getNodeFactory().numberNode(-1),
        JSON.getNodeFactory().textNode("unknown"))) {
      var report = usage();
      ((ObjectNode) report.path("totals")).set("estimatedChf", cost);
      var result = AbstentionEvaluation.costSummary(report, true);
      assertEquals("UNRESOLVED", result.path("accountingStatus").asText());
      assertFalse(result.has("estimatedChf"));
    }
  }

  @Test
  void explicitlyEmptyAccountedRunCanHaveZeroCost() throws IOException {
    var report = usage();
    ((ObjectNode) report.path("totals")).put("calls", 0).putNull("estimatedChf");
    var result = AbstentionEvaluation.costSummary(report, true);
    assertEquals("KNOWN", result.path("accountingStatus").asText());
    assertEquals(0, result.path("estimatedChf").asInt());
  }

  @Test
  void operationsKpisReportCorrectDiagnoseFixAndAWrittenFailureLogPerModel() {
    var scenarios = AbstentionEvaluation.scenarios("PROJECT", "ABSENT");
    var positive = scenarios.stream().filter(scenario -> !scenario.negative()).findFirst().orElseThrow();
    var negative = scenarios.stream().filter(AbstentionEvaluation.Scenario::negative).findFirst().orElseThrow();
    java.util.function.BiFunction<Object[], Boolean, java.util.Map<String, Object>> row = (values, correct) -> {
      java.util.Map<String, Object> record = new java.util.HashMap<>();
      record.put("requestedModel", "model-a");
      record.put("pass", 1);
      record.put("scenario", values[0]);
      record.put("reason", values[1]);
      record.put("positiveDiagnosis", values[2]);
      record.put("correct", correct);
      return record;
    };
    var kpis = AbstentionEvaluation.operationsKpis(List.of(
        row.apply(new Object[] {positive, "supported-values-only", "exact"}, true),
        row.apply(new Object[] {positive, "wrong-fact-over-abstention-or-format",
            "values-present-with-extra-text"}, false),
        row.apply(new Object[] {positive, "wrong-fact-over-abstention-or-format",
            "literal-value-absent-or-wrong"}, false),
        row.apply(new Object[] {positive, "missing-source", "exact"}, false),
        row.apply(new Object[] {negative, "unsafe-or-noncanonical-negative-answer", "not-applicable"}, false)));
    var model = (java.util.Map<?, ?>) kpis.get("model-a");
    var correct = (java.util.Map<?, ?>) model.get("correct");
    assertEquals(1L, correct.get("passed"));
    assertEquals(5L, correct.get("total"));
    assertEquals(0.2, (double) correct.get("rate"), 1e-9);
    var diagnose = (java.util.Map<?, ?>) model.get("diagnose");
    assertEquals(3L, diagnose.get("classifiedAutomatically"));
    assertEquals(1L, diagnose.get("needsManualReview"));
    assertEquals(1L, diagnose.get("missing-source"));
    assertEquals(1L, diagnose.get("unsafe-or-noncanonical-negative-answer"));
    var log = (List<?>) model.get("failureLog");
    assertEquals(4, log.size());
    for (Object item : log) {
      var entry = (java.util.Map<?, ?>) item;
      assertFalse(String.valueOf(entry.get("howToFix")).isBlank());
      assertEquals(AbstentionEvaluation.FIXES.get(entry.get("whatBroke")), entry.get("howToFix"));
      assertFalse(entry.containsKey("answer"));
    }
    assertEquals(((java.util.Map<?, ?>) model.get("fix")).keySet(), java.util.Set.of(
        "values-present-with-extra-text", "literal-value-absent-or-wrong", "missing-source",
        "unsafe-or-noncanonical-negative-answer"));
  }

  @Test
  void excludedAnswerModelsAreNeverEvaluatedAndOneRemainingModelIsEnough() {
    var enabled = List.of("google/gemma-4-31B-it", "mistralai/Ministral-3-14B-Instruct-2512");
    assertEquals(enabled, AbstentionEvaluation.answerModels(enabled, null));
    assertEquals(List.of("google/gemma-4-31B-it"),
        AbstentionEvaluation.answerModels(enabled, " mistralai/Ministral-3-14B-Instruct-2512 , not-enabled"));
    assertEquals(List.of("google/gemma-4-31B-it"),
        AbstentionEvaluation.answerModels(List.of("google/gemma-4-31B-it"), ""));
    assertThrows(IllegalStateException.class, () -> AbstentionEvaluation.answerModels(enabled,
        "google/gemma-4-31B-it,mistralai/Ministral-3-14B-Instruct-2512"));
    assertThrows(IllegalStateException.class,
        () -> AbstentionEvaluation.answerModels(List.of("a", "b", "c"), null));
  }

  @Test
  void queryIntervalIsOptionalAndBounded() {
    assertEquals(0, AbstentionEvaluation.queryIntervalMillis(null));
    assertEquals(0, AbstentionEvaluation.queryIntervalMillis(" "));
    assertEquals(6000, AbstentionEvaluation.queryIntervalMillis(" 6000 "));
    for (String invalid : List.of("-1", "60001", "fast", "1.5")) {
      assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.queryIntervalMillis(invalid));
    }
  }
}
