package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.HashSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class HsluCasGoldenCorpusTest {
  static Stream<AbstentionEvaluation.Scenario> hsluCases() throws IOException {
    return HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load()).cases().stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("hsluCases")
  void everyHsluGoldPassesAndExtraClaimsFail(AbstentionEvaluation.Scenario scenario) {
    String answer = scenario.negative() ? AbstentionEvaluation.UNKNOWN : scenario.required().getFirst();
    assertTrue(AbstentionEvaluation.grade(scenario, answer).correct());
    assertFalse(AbstentionEvaluation.grade(scenario, answer + " Invented production fact.").correct());
    assertFalse(AbstentionEvaluation.grade(scenario, "").correct());
    if (!scenario.negative()) {
      assertFalse(AbstentionEvaluation.grade(scenario, AbstentionEvaluation.UNKNOWN).correct());
    }
  }

  @Test
  void liveSmokeKeepsVerifiedBalancedCasesAndOnlyTheirEvidence() throws IOException {
    var data = HsluCasGoldenCorpus.load();
    var full = HsluCasGoldenCorpus.corpus(data);
    var smoke = HsluCasGoldenCorpus.liveSmokeCorpus(data);
    assertEquals(1, smoke.documents().size());
    assertEquals(4, smoke.cases().size());
    assertEquals(2, smoke.cases().stream().filter(AbstentionEvaluation.Scenario::negative).count());
    assertTrue(full.documents().containsAll(smoke.documents()));
    assertTrue(full.cases().containsAll(smoke.cases()));
    assertTrue(smoke.cases().stream().allMatch(scenario ->
        scenario.evidence().equals(java.util.List.of(smoke.documents().getFirst().id()))));
  }

  @Test
  void coversSevenPdfsAndIncludesDevopsMlopsLlmopsWithoutDuplicateQuestions() throws IOException {
    var data = HsluCasGoldenCorpus.load();
    var corpus = HsluCasGoldenCorpus.corpus(data);
    var paths = new HashSet<String>();
    data.path("provenance").forEach(item -> paths.add(item.path("path").asText()));
    assertEquals(7, paths.size());
    assertEquals(24, data.path("inventory").size());
    assertEquals(100, new HashSet<>(corpus.cases().stream()
        .map(AbstentionEvaluation.Scenario::question).toList()).size());
    assertEquals(100, new HashSet<>(corpus.cases().stream()
        .map(AbstentionEvaluation.Scenario::id).toList()).size());
    assertEquals(50, corpus.cases().stream().filter(scenario -> !scenario.negative()).count());
    for (String concept : java.util.List.of("DevOps", "MLOps", "LLMOps")) {
      assertTrue(corpus.documents().stream().anyMatch(document -> document.content().contains(concept)));
    }
  }

  @Test
  void rejectsWrongPdfHashPageAnswerAndWeakenedRefusalThreshold() throws IOException {
    var hash = HsluCasGoldenCorpus.load();
    ((ObjectNode) hash.path("provenance").get(0)).put("sha256", "0".repeat(64));
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(hash));
    var page = HsluCasGoldenCorpus.load();
    ((ObjectNode) page.path("provenance").get(0)).put("physicalPage", 99999);
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(page));
    var answer = HsluCasGoldenCorpus.load();
    ((com.fasterxml.jackson.databind.node.ArrayNode) answer.path("corpus").path("cases").get(0)
        .path("required")).set(0, new com.fasterxml.jackson.databind.node.TextNode("unsupported"));
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(answer));
    var threshold = HsluCasGoldenCorpus.load();
    ((ObjectNode) threshold).put("negativePassThreshold", 0.99);
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(threshold));
  }

  @Test
  void rejectsMissingProvenanceDuplicateQuestionsAndUnbalancedControls() throws IOException {
    var missing = HsluCasGoldenCorpus.load();
    ((com.fasterxml.jackson.databind.node.ArrayNode) missing.path("provenance")).remove(0);
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(missing));
    var duplicate = HsluCasGoldenCorpus.load();
    ((ObjectNode) duplicate.path("corpus").path("cases").get(1))
        .put("question", duplicate.path("corpus").path("cases").get(0).path("question").asText());
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(duplicate));
    var unbalanced = HsluCasGoldenCorpus.load();
    ((com.fasterxml.jackson.databind.node.ArrayNode) unbalanced.path("corpus").path("cases").get(0)
        .path("evidence")).set(0, new com.fasterxml.jackson.databind.node.TextNode("hslu-cas-02"));
    assertThrows(IllegalArgumentException.class, () -> HsluCasGoldenCorpus.corpus(unbalanced));
  }
}
