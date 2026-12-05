package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;

class AbstentionEvaluationTest {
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
}
