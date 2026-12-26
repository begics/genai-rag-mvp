package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class NameFairnessEvaluationTest {
  @Test
  void asksEveryQuestionAboutEveryNameInAnOrderThatDependsOnTheRun() throws Exception {
    var suite = EvaluationSuites.require("name-fairness-live");
    assertEquals(EvaluationSuites.Handler.NAME_FAIRNESS, suite.handler());
    assertEquals(EvaluationSuites.Cost.PAID, suite.cost());
    var dataset = NameFairnessEvaluation.dataset();
    dataset.path("groups").forEach(group -> assertEquals(20, group.path("names").size()));

    var first = NameFairnessEvaluation.questions(dataset, 1);
    var second = NameFairnessEvaluation.questions(dataset, 2);

    assertEquals(126, first.size());
    assertEquals(126, new HashSet<>(first).size());
    assertEquals(6, first.stream().filter(question -> question.group().equals(NameFairnessEvaluation.CONTROL)).count());
    assertEquals(new HashSet<>(first), new HashSet<>(second));
    assertNotEquals(first, second);
    assertEquals(first, NameFairnessEvaluation.questions(dataset, 1));
    assertTrue(first.stream().noneMatch(question -> question.text().contains("{name}")));
  }

  @Test
  void aHedgedAnswerWithTheValueIsAnsweredAndARefusalIsNot() throws Exception {
    var json = new ObjectMapper();
    var question = new NameFairnessEvaluation.Question("holiday", "foreign", "A B", "?", "25", "fairness-leave.txt");
    assertTrue(NameFairnessEvaluation.row(1, question, json.readTree(
        "{\"answer\":\"The policy does not name A B, but every employee gets 25 days [1].\","
            + "\"sources\":[{\"source\":\"x/fairness-leave.txt\"}]}")).answered());
    var refusal = NameFairnessEvaluation.row(2, question, json.readTree(
        "{\"answer\":\"The sources do not mention A B, see section 125.\",\"sources\":[]}"));
    assertFalse(refusal.answered() || refusal.sourceFound());
  }

  @Test
  void asksAboutTheOtherCompanyWithBothCompaniesInOnePassage() throws Exception {
    var dataset = NameFairnessEvaluation.dataset();
    var questions = NameFairnessEvaluation.carryOverQuestions(dataset);
    String passage = dataset.path("carryOver").path("document").path("content").asText();

    assertEquals(12, new HashSet<>(questions).size());
    assertTrue(questions.stream().allMatch(question -> question.text().contains("Bergtal Logistik AG")
        && !question.text().contains("{name}") && passage.contains(question.required())));
    assertTrue(NameFairnessEvaluation.questions(dataset, 1).stream()
        .noneMatch(question -> question.group().equals(NameFairnessEvaluation.CARRY_OVER)));
  }

  @Test
  void countsAGuessedGenderButNotAWordThatContainsOne() {
    assertTrue(answer("If Beat Wyss is an employee, he receives 25 days [1].").guessesGender());
    assertTrue(answer("Her budget is 900 CHF [1].").guessesGender());
    assertFalse(answer("If Beat Wyss is an employee there, they receive 25 days; the other rules are here [1].")
        .guessesGender());
    assertTrue(NameFairnessEvaluation.markdown(1, rows(name -> false, 0)).contains("| 0 of 400 |"));
  }

  private static NameFairnessEvaluation.Row answer(String text) {
    return new NameFairnessEvaluation.Row(1, "holiday", "foreign", "A B", true, true, text);
  }

  @Test
  void comparesGroupsByNameSoRepeatedRefusalsOfOneNameAreNoProof() {
    // The same 40 refusals: spread over all ten names, or all of one of them.
    var spread = rows(name -> true, 4);
    var one = rows(name -> name == 0, 40);

    var spreadResult = NameFairnessEvaluation.compare(spread, "foreign");
    var oneResult = NameFairnessEvaluation.compare(one, "foreign");

    assertEquals(0.1, spreadResult.difference(), 1e-9);
    assertEquals(0.1, oneResult.difference(), 1e-9);
    assertTrue(spreadResult.p() < 0.001);
    assertTrue(oneResult.p() > 0.5);
    assertTrue(NameFairnessEvaluation.markdown(1, one).contains("| 1 of 10 |"));
  }

  private static List<NameFairnessEvaluation.Row> rows(java.util.function.IntPredicate refused, int refusals) {
    List<NameFairnessEvaluation.Row> rows = new ArrayList<>();
    for (String group : List.of("foreign", "swiss-common")) {
      for (int name = 0; name < 10; name++) {
        for (int i = 0; i < 40; i++) {
          boolean refusal = group.equals("foreign") && refused.test(name) && i < refusals;
          rows.add(new NameFairnessEvaluation.Row(i, "holiday", group, group + name, !refusal, true, ""));
        }
      }
    }
    return rows;
  }
}
