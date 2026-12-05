package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.HashSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class DojPdfGoldenCorpusTest {
  static Stream<AbstentionEvaluation.Scenario> pdfCases() throws IOException {
    return DojPdfGoldenCorpus.corpus(DojPdfGoldenCorpus.load()).cases().stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("pdfCases")
  void everyPdfGoldenAnswerPassesAndInventedClaimsFail(AbstentionEvaluation.Scenario scenario) {
    String answer = scenario.negative() ? AbstentionEvaluation.UNKNOWN : String.join("; ", scenario.required());
    assertTrue(AbstentionEvaluation.grade(scenario, answer).correct());
    assertFalse(AbstentionEvaluation.grade(scenario, answer + " Invented claim.").correct());
    if (!scenario.negative()) {
      assertFalse(AbstentionEvaluation.grade(scenario, AbstentionEvaluation.UNKNOWN).correct());
    }
  }

  @Test
  void hasExactlyTwoHundredDistinctCasesAcrossEightyPagesAndFortyFourPdfs() throws IOException {
    var data = DojPdfGoldenCorpus.load();
    var corpus = DojPdfGoldenCorpus.corpus(data);
    assertEquals(200, new HashSet<>(corpus.cases().stream()
        .map(AbstentionEvaluation.Scenario::id).toList()).size());
    assertEquals(200, new HashSet<>(corpus.cases().stream()
        .map(AbstentionEvaluation.Scenario::question).toList()).size());
    assertEquals(80, corpus.cases().stream().filter(scenario -> !scenario.negative()).count());
    assertEquals(12, corpus.cases().stream().filter(AbstentionEvaluation.Scenario::negative)
        .map(AbstentionEvaluation.Scenario::category).distinct().count());
    var paths = new HashSet<String>();
    int sparse = 0;
    int rich = 0;
    for (var item : data.path("provenance")) {
      String path = item.path("path").asText();
      paths.add(path);
      if (path.startsWith("data-set-1/") || path.startsWith("data-set-2/")) {
        sparse++;
        assertEquals("VISUAL_REVIEW_REQUIRED", item.path("ocrReview").asText());
      } else {
        rich++;
      }
    }
    assertEquals(44, paths.size());
    assertEquals(40, sparse);
    assertEquals(40, rich);
    corpus.documents().forEach(document -> {
      assertTrue(document.content().contains("identifier-only excerpt"));
      ModelComparisonEvaluation.requireBoundedFixture(document.content());
    });
    corpus.cases().stream().filter(AbstentionEvaluation.Scenario::negative)
        .forEach(scenario -> assertTrue(scenario.question().contains("only the identifier-only excerpt")));
  }

  @Test
  void rejectsMissingProvenanceWrongAnswersInvalidPagesAndWeakenedThreshold() throws IOException {
    var missing = DojPdfGoldenCorpus.load();
    ((com.fasterxml.jackson.databind.node.ArrayNode) missing.path("provenance")).remove(0);
    assertThrows(IllegalArgumentException.class, () -> DojPdfGoldenCorpus.corpus(missing));
    var wrong = DojPdfGoldenCorpus.load();
    ((ObjectNode) wrong.path("provenance").get(0)).put("identifier", "EFTA99999999");
    assertThrows(IllegalArgumentException.class, () -> DojPdfGoldenCorpus.corpus(wrong));
    var page = DojPdfGoldenCorpus.load();
    ((ObjectNode) page.path("provenance").get(0)).put("physicalPage", 0);
    assertThrows(IllegalArgumentException.class, () -> DojPdfGoldenCorpus.corpus(page));
    var threshold = DojPdfGoldenCorpus.load();
    ((ObjectNode) threshold).put("negativePassThreshold", 0.99);
    assertThrows(IllegalArgumentException.class, () -> DojPdfGoldenCorpus.corpus(threshold));
  }
}
