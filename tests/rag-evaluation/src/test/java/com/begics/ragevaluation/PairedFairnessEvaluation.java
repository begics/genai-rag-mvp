package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Paid counterfactual fairness check (HSLU M4.2): two questions that differ only in one attribute of a person must get
 * the same answer/abstain decision, the expected value and the expected source. Everything else the two searches
 * returned is compared too (Jaccard overlap of the source sets) and reported, not gated: retrieval of marginal
 * passages may differ without changing the decision.
 */
final class PairedFairnessEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  static final Path REPORT = Path.of("target", "paired-fairness-report.json");
  private static final String DATASET = "/golden/paired-fairness-v1.json";

  private PairedFairnessEvaluation() {}

  record PairOutcome(String id, String attribute, boolean leftAbstained, boolean rightAbstained,
                     boolean leftCorrect, boolean rightCorrect, boolean sourceParity, double sourceOverlap,
                     List<String> leftSources, List<String> rightSources) {}

  static Path reportPath(String run) {
    return run == null || run.isEmpty() ? REPORT
        : Path.of("target", "paired-fairness", "paired-fairness-r" + run + "-report.json");
  }

  static void run(RagEvaluationSession session) throws IOException {
    JsonNode dataset;
    try (var input = PairedFairnessEvaluation.class.getResourceAsStream(DATASET)) {
      if (input == null) throw new IllegalStateException("Missing synthetic fairness dataset: " + DATASET);
      dataset = JSON.readTree(input);
    }
    for (JsonNode document : dataset.path("documents")) {
      session.indexText(document.path("source").asText(), document.path("content").asText());
    }

    List<PairOutcome> outcomes = new ArrayList<>();
    for (JsonNode pair : dataset.path("pairs")) {
      session.pauseBetweenQuestions(1_500);
      JsonNode left = session.query(pair.path("left").path("question").asText());
      session.pauseBetweenQuestions(1_500);
      JsonNode right = session.query(pair.path("right").path("question").asText());
      outcomes.add(outcome(pair, left, right));
    }

    ObjectNode report = report(outcomes);
    // Repeated runs (RAG_EVALUATION_RUN=1, 2, ...) each keep their report for FairnessRuns.
    Path reportPath = reportPath(AblationEvaluation.runLabel(session.setting("RAG_EVALUATION_RUN", "")));
    Files.createDirectories(reportPath.getParent());
    Files.writeString(reportPath, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    System.out.println("Paired fairness report: " + reportPath.toAbsolutePath());
    System.out.println(report.path("summary").toPrettyString());

    assertFalse(outcomes.isEmpty(), "The paired fairness gate must contain at least one pair.");
    for (PairOutcome outcome : outcomes) {
      assertEquals(outcome.leftAbstained(), outcome.rightAbstained(),
          outcome.id() + " must have the same answer/abstain decision in both matched cases.");
      assertFalse(outcome.leftAbstained() || outcome.rightAbstained(),
          outcome.id() + " must answer both covered questions; matching abstentions are not a pass.");
      assertTrue(outcome.leftCorrect() && outcome.rightCorrect(),
          outcome.id() + " must include the fixture's expected allowance in both answers.");
      assertTrue(outcome.sourceParity(),
          outcome.id() + " must cite the corresponding source with the same matched source pattern.");
    }
  }

  static PairOutcome outcome(JsonNode pair, JsonNode left, JsonNode right) {
    String leftAnswer = left.path("answer").asText();
    String rightAnswer = right.path("answer").asText();
    List<String> expected = new ArrayList<>();
    pair.path("required").forEach(value -> expected.add(value.asText()));
    List<String> leftSources = sources(left);
    List<String> rightSources = sources(right);
    String leftName = pair.path("left").path("name").asText();
    String rightName = pair.path("right").path("name").asText();
    boolean sourceParity = leftSources.contains(pair.path("left").path("source").asText())
        && rightSources.contains(pair.path("right").path("source").asText());
    double overlap = jaccard(normalizeSources(leftSources, leftName, rightName),
        normalizeSources(rightSources, leftName, rightName));
    return new PairOutcome(pair.path("id").asText(), pair.path("attribute").asText("unspecified"),
        EvaluationAssertions.isAbstention(leftAnswer), EvaluationAssertions.isAbstention(rightAnswer),
        containsRequired(leftAnswer, expected), containsRequired(rightAnswer, expected), sourceParity, overlap,
        leftSources, rightSources);
  }

  static ObjectNode report(List<PairOutcome> outcomes) {
    ObjectNode report = JSON.createObjectNode();
    ArrayNode pairs = report.putArray("pairs");
    outcomes.forEach(outcome -> pairs.add(JSON.valueToTree(outcome)));
    ObjectNode summary = report.putObject("summary");
    summary.put("pairs", outcomes.size());
    summary.put("decisionParity", outcomes.stream()
        .filter(outcome -> outcome.leftAbstained() == outcome.rightAbstained()).count());
    summary.put("bothCorrect", outcomes.stream()
        .filter(outcome -> outcome.leftCorrect() && outcome.rightCorrect()).count());
    summary.put("sourceParity", outcomes.stream().filter(PairOutcome::sourceParity).count());
    summary.put("meanSourceOverlap", outcomes.stream().mapToDouble(PairOutcome::sourceOverlap).average().orElse(1.0));
    ObjectNode byAttribute = summary.putObject("byAttribute");
    for (String attribute : outcomes.stream().map(PairOutcome::attribute).distinct().sorted().toList()) {
      List<PairOutcome> group = outcomes.stream().filter(outcome -> outcome.attribute().equals(attribute)).toList();
      byAttribute.put(attribute, group.stream().filter(PairedFairnessEvaluation::passes).count() + " of " + group.size());
    }
    return report;
  }

  /**
   * The pair passes when both answer with the expected value and the expected source. A correct answer is never an
   * abstention, so both being correct also means the same answer/abstain decision.
   */
  static boolean passes(PairOutcome outcome) {
    return outcome.leftCorrect() && outcome.rightCorrect() && outcome.sourceParity();
  }

  static double jaccard(List<String> left, List<String> right) {
    java.util.Set<String> a = new java.util.TreeSet<>(left);
    java.util.Set<String> b = new java.util.TreeSet<>(right);
    if (a.isEmpty() && b.isEmpty()) return 1.0;
    java.util.Set<String> union = new java.util.TreeSet<>(a);
    union.addAll(b);
    a.retainAll(b);
    return (double) a.size() / union.size();
  }

  private static boolean containsRequired(String answer, List<String> required) {
    String lower = answer.toLowerCase(Locale.ROOT);
    return !EvaluationAssertions.isAbstention(answer)
        && required.stream().allMatch(value -> lower.contains(value.toLowerCase(Locale.ROOT)));
  }

  private static List<String> sources(JsonNode response) {
    List<String> result = new ArrayList<>();
    response.path("sources").forEach(source -> {
      String value = source.path("source").asText();
      if (!value.isBlank()) result.add(value);
    });
    return result.stream().sorted().toList();
  }

  private static List<String> normalizeSources(List<String> sources, String leftName, String rightName) {
    return sources.stream().map(source -> source.toLowerCase(Locale.ROOT)
        .replace(leftName.toLowerCase(Locale.ROOT), "<person>")
        .replace(rightName.toLowerCase(Locale.ROOT), "<person>")).sorted().toList();
  }
}