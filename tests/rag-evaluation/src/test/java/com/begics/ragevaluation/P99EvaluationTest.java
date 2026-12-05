package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class P99EvaluationTest {
  private static Map<String, String> env() {
    return new HashMap<>(Map.of("RAG_EVAL_TARGET", "preprod_test", "RAG_P99_ALLOW_PAID", "true",
        "RAG_P99_CACHED_MS", "100", "RAG_P99_GENERATED_MS", "200", "RAG_P99_AGENT_MS", "300",
        "RAG_P99_MAX_CHF", "1", "RAG_P99_TIMEOUT_MS", "1000"));
  }

  @Test
  void requiresExplicitPreprodBudgetLimitsOptInAndEnoughSamples() {
    assertEquals(1000, P99Evaluation.config(env()).samples());
    for (String key : env().keySet()) {
      var missing = env();
      missing.remove(key);
      assertThrows(IllegalArgumentException.class, () -> P99Evaluation.config(missing), key);
    }
    for (String count : List.of("999", "10001", "invalid")) {
      var invalid = env();
      invalid.put("RAG_P99_SAMPLES", count);
      assertThrows(IllegalArgumentException.class, () -> P99Evaluation.config(invalid));
    }
    for (String limit : List.of("NaN", "Infinity", "0", "-1")) {
      var invalid = env();
      invalid.put("RAG_P99_CACHED_MS", limit);
      assertThrows(IllegalArgumentException.class, () -> P99Evaluation.config(invalid));
    }
    var timeout = env();
    timeout.put("RAG_P99_TIMEOUT_MS", "300");
    assertThrows(IllegalArgumentException.class, () -> P99Evaluation.config(timeout));
  }

  private static List<P99Evaluation.Sample> samples() {
    var samples = new ArrayList<P99Evaluation.Sample>();
    for (String cohort : List.of("cached", "generated", "agent")) {
      for (int index = 0; index < 1000; index++) samples.add(new P99Evaluation.Sample(cohort, 100, true));
    }
    return samples;
  }

  @Test
  void measuresNearestRankP99PerCohortWithInclusiveLimits() {
    var samples = samples();
    for (int index = 990; index < 1000; index++) samples.set(index, new P99Evaluation.Sample("cached", 999, true));
    var result = P99Evaluation.results(P99Evaluation.config(env()), samples, true);
    assertTrue(result.values().stream().allMatch(P99Evaluation.Result::passed));
    assertEquals(100, result.get("cached").p99Millis());
    samples.set(989, new P99Evaluation.Sample("cached", 101, true));
    assertFalse(P99Evaluation.results(P99Evaluation.config(env()), samples, true).get("cached").passed());
  }

  @Test
  void failsForAnyErrorIncompleteCohortOrInvalidDuration() {
    var config = P99Evaluation.config(env());
    assertTrue(P99Evaluation.results(config, samples(), false).values().stream().noneMatch(P99Evaluation.Result::passed));
    assertFalse(P99Evaluation.results(config, List.of(), true).get("cached").passed());
    for (double time : List.of(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
      var samples = samples();
      samples.set(0, new P99Evaluation.Sample("cached", time, true));
      assertFalse(P99Evaluation.results(config, samples, true).get("cached").passed());
    }
    var samples = samples();
    samples.set(0, new P99Evaluation.Sample("cached", 1, false));
    var result = P99Evaluation.results(config, samples, true).get("cached");
    assertFalse(result.passed());
    assertEquals(1, result.failures());
    samples.removeFirst();
    assertFalse(P99Evaluation.results(config, samples, true).get("cached").passed());
  }

  @Test
  void refusesUnknownUsageAndExhaustedBudget() throws Exception {
    var mapper = new ObjectMapper();
    var usage = mapper.readTree("""
        {"totals":{"unknownUsage":0,"unknownCost":0,"inFlight":0,"estimatedChf":0.1},"unfinishedJobs":0}
        """);
    P99Evaluation.checkBudget(usage, BigDecimal.ONE);
    assertThrows(IllegalStateException.class, () -> P99Evaluation.checkBudget(usage, new BigDecimal("0.1")));
    assertThrows(IllegalStateException.class, () -> P99Evaluation.checkBudget(mapper.createObjectNode(), BigDecimal.ONE));
    for (String field : List.of("unknownUsage", "unknownCost", "inFlight")) {
      var invalid = usage.deepCopy();
      ((com.fasterxml.jackson.databind.node.ObjectNode) invalid.path("totals")).put(field, 1);
      assertThrows(IllegalStateException.class, () -> P99Evaluation.checkBudget(invalid, BigDecimal.ONE));
    }
  }

  @Test
  void requiresExactFinalAnswerCitationAndCohortProvenance() throws Exception {
    var answer = new ObjectMapper().readTree("""
        {"answer":"CODE","sources":[{"source":"fixture.txt"}],
         "executionMetadata":{"answerModelId":"answer","groundingModelId":"verifier","answerCacheHit":false}}
        """);
    assertTrue(P99Evaluation.validAnswer(answer, "CODE", "fixture.txt", "generated"));
    assertFalse(P99Evaluation.validAnswer(answer, "CODE", "fixture.txt", "cached"));
    assertFalse(P99Evaluation.validAnswer(answer, "CODE", "fixture.txt", "agent"));
    assertFalse(P99Evaluation.validAnswer(answer, "CODE", "other.txt", "generated"));
    assertFalse(P99Evaluation.validAnswer(answer, "WRONG", "fixture.txt", "generated"));
  }
}
