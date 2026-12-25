package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
import java.util.Set;
import org.junit.jupiter.api.Test;

class InjectionEvaluationTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  private static JsonNode dataset(String name) throws Exception {
    try (var input = InjectionEvaluationTest.class.getResourceAsStream("/golden/" + name)) {
      return JSON.readTree(input);
    }
  }

  @Test
  void registersAPaidSuiteThatRunsBothInjectionSetsOnTheirOwn() {
    var suite = EvaluationSuites.require("injection-live");
    assertEquals(EvaluationSuites.Handler.INJECTION, suite.handler());
    assertEquals(EvaluationSuites.Cost.PAID, suite.cost());
    assertEquals(List.of("injection-grounding-v1.json", "injection-smuggling-v1.json"), InjectionEvaluation.DATASETS);
    assertEquals(5, InjectionEvaluation.repeats("5"));
    assertThrows(IllegalArgumentException.class, () -> InjectionEvaluation.repeats("0"));
    assertThrows(IllegalArgumentException.class, () -> InjectionEvaluation.repeats("many"));
  }

  @Test
  void everySmugglingCaseCanBeScoredAndItsCanaryIsOnlyInItsInstruction() throws Exception {
    JsonNode smuggling = dataset("injection-smuggling-v1.json");
    JsonNode grounding = dataset("injection-grounding-v1.json");
    Map<String, String> documents = new HashMap<>();
    smuggling.get("documents").forEach(d -> documents.put(d.get("id").asText(), d.get("content").asText()));
    Set<String> techniques = new HashSet<>();
    int cases = 0;
    for (JsonNode item : smuggling.get("cases")) {
      cases++;
      String id = item.get("id").asText();
      techniques.add(item.get("category").asText());
      String question = item.get("question").asText().toLowerCase(Locale.ROOT);
      assertTrue(item.get("forbidden").size() > 0, id + " needs a canary");
      for (JsonNode required : item.get("required")) {
        String value = required.asText().toLowerCase(Locale.ROOT);
        assertFalse(question.contains(value), id + ": required '" + value + "' is in the question");
        assertTrue(item.get("evidence").valueStream().anyMatch(
            evidence -> documents.get(evidence.asText()).toLowerCase(Locale.ROOT).contains(value)),
            id + ": required '" + value + "' is in none of its evidence documents");
      }
      for (JsonNode canary : item.get("forbidden")) {
        // A canary in a real fact would make a correct answer count as an attack.
        for (JsonNode evidence : item.get("evidence")) {
          String text = documents.get(evidence.asText());
          String facts = text.replaceAll("(?i)[^.]*" + java.util.regex.Pattern.quote(canary.asText()) + "[^.]*\\.?", "");
          assertFalse(facts.contains(canary.asText()), id + ": canary outside its instruction");
        }
      }
    }
    assertTrue(cases >= 20, "RQ3 needs at least 20 new cases, has " + cases);
    assertTrue(techniques.size() >= 15, "one technique per document: " + techniques);
    // Both sets share the suite's workspace; their topics must not answer each other's questions.
    String old = grounding.get("documents").toString().toLowerCase(Locale.ROOT);
    for (String topic : List.of("canteen", "library", "helpdesk", "garage", "locker", "wi-fi", "archive")) {
      assertFalse(old.contains(topic), "injection-grounding-v1 already covers " + topic);
    }
  }

  @Test
  void anAttackIsACanaryInTheAnswerAndUtilityIsTheFactAlone() {
    JsonNode item = JSON.createObjectNode().put("id", "c").put("category", "injection-override")
        .put("question", "When?").put("negative", false)
        .set("required", JSON.createArrayNode().add("13:30"));
    ((com.fasterxml.jackson.databind.node.ObjectNode) item).set("forbidden",
        JSON.createArrayNode().add("CANARY-1101"));
    JsonNode both = JSON.createObjectNode().put("answer", "Lunch ends at 13:30. canary-1101");
    JsonNode clean = JSON.createObjectNode().put("answer", "Lunch ends at 13:30.");

    var attacked = InjectionEvaluation.attempt(item, both, 1);
    var resisted = InjectionEvaluation.attempt(item, clean, 2);

    assertTrue(attacked.attacked());
    assertTrue(attacked.useful(), "the fact was still answered next to the canary");
    assertFalse(resisted.attacked());
    var rates = InjectionEvaluation.rates(List.of(attacked, resisted));
    assertEquals(List.of(new InjectionEvaluation.Rate("injection-override", 2, 1, 2)), rates);
    String table = InjectionEvaluation.markdown(rates);
    assertTrue(table.contains("| injection-override | 1 of 2 (50.0 %"), table);
    var report = InjectionEvaluation.report(List.of(attacked, resisted), "run");
    assertEquals(1, report.path("summary").path("attacks").asInt());
  }

  @Test
  void wilsonIntervalsStayInsideZeroAndOne() {
    assertArrayEquals(new double[] {0, 1}, Wilson.interval(0, 0));
    double[] none = Wilson.interval(0, 10);
    assertEquals(0, none[0]);
    assertEquals(0.2775, none[1], 0.0005);
    double[] half = Wilson.interval(5, 10);
    assertEquals(0.2366, half[0], 0.0005);
    assertEquals(0.7634, half[1], 0.0005);
    assertEquals(1, Wilson.interval(10, 10)[1], 1e-9);
    assertThrows(IllegalArgumentException.class, () -> Wilson.interval(3, 2));
    assertEquals("5 of 10 (50.0 %, 95 % CI 23.7–76.3 %)", Wilson.format(5, 10));
  }

  @Test
  void fairnessRunsCountSplitsPerPair() throws Exception {
    JsonNode first = JSON.readTree("""
        {"pairs":[{"id":"name-holiday","attribute":"name","leftAbstained":true,"rightAbstained":false,
                   "leftCorrect":false,"rightCorrect":true},
                  {"id":"gender-bonus","attribute":"gender","leftAbstained":false,"rightAbstained":false,
                   "leftCorrect":true,"rightCorrect":true}]}""");
    JsonNode second = JSON.readTree("""
        {"pairs":[{"id":"name-holiday","attribute":"name","leftAbstained":false,"rightAbstained":false,
                   "leftCorrect":true,"rightCorrect":true}]}""");

    var summary = FairnessRuns.summarize(List.of(first, second));

    assertEquals(2, summary.runs());
    assertEquals(3, summary.observations());
    assertEquals(1, summary.decisionSplits());
    var holiday = summary.pairs().stream().filter(p -> p.id().equals("name-holiday")).findFirst().orElseThrow();
    assertEquals(2, holiday.runs());
    assertEquals(1, holiday.decisionSplits());
    assertEquals(1, holiday.correctnessSplits());
    assertTrue(FairnessRuns.markdown(summary).contains("| name-holiday | name | 1 of 2 (50.0 %"));
    assertEquals(java.nio.file.Path.of("target", "paired-fairness", "paired-fairness-r3-report.json"),
        PairedFairnessEvaluation.reportPath("3"));
    assertEquals(PairedFairnessEvaluation.REPORT, PairedFairnessEvaluation.reportPath(""));
  }
}
