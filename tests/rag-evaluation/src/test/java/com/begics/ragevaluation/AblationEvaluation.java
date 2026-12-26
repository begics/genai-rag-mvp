package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertFalse;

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
 * Paid pipeline ablation, one arm per deployment (Transferarbeit RQ1). Every arm answers the same questions, those of
 * the corrective-live datasets, anew (no answer cache), and writes a per-arm report; {@link AblationComparison} then
 * compares the arms pairwise. Exploratory: no pass mark is applied here.
 */
final class AblationEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  /** Main arms are cumulative (A0..A3) plus the agent (A4); H (HyDE) and R (quote-first retry) are side arms of A3. */
  static final List<String> ARMS = List.of("A0", "A1", "A2", "A3", "A4", "H", "R", "D");
  /**
   * The corrective-live datasets plus a hard set made for the ablation alone: on the corrective-live sets every arm
   * scored 36 of 36 on 2026-12-23 and the grounding check rejected no first answer, so they could not separate arms.
   */
  static final List<String> DATASETS = java.util.stream.Stream.concat(CorrectiveEvaluation.DATASETS.stream(),
      java.util.stream.Stream.of("ablation-hard-grounding-v1.json")).toList();
  /**
   * The question sets an arm can run (RAG_EVALUATION_ABLATION_SET): {@code hard}, the datasets above, or
   * {@code grounding}, the 200 cases of grounding-v1 on their own. They never share a workspace: grounding-v1 asks for
   * a refusal on a calibration date that the hard set's documents state for another instrument.
   */
  static final List<String> SETS = List.of("hard", "grounding");
  /** One fixed project name, so every arm and run gets identical grounding-v1 questions. */
  static final String GROUNDING_PROJECT = "EVAL-ABLATION-7";

  private AblationEvaluation() {}

  static void run(RagEvaluationSession session) throws IOException {
    if (!"true".equalsIgnoreCase(session.setting("RAG_EVALUATION_ABLATION_ENABLED", "false"))) {
      throw new IllegalStateException("Set RAG_EVALUATION_ABLATION_ENABLED=true only on the evaluation deployment.");
    }
    String arm = requireArm(session.setting("RAG_EVALUATION_ABLATION_ARM", ""));
    verifyDeploymentArm(arm, session.activeAblationArm());
    String endpoint = endpoint(arm);
    String set = requireSet(session.setting("RAG_EVALUATION_ABLATION_SET", ""));
    List<JsonNode> cases;
    if ("grounding".equals(set)) {
      for (var document : groundingDocuments().entrySet()) {
        session.indexText("grounding-" + document.getKey() + ".txt", document.getValue());
      }
      cases = groundingCases();
    } else {
      cases = CorrectiveEvaluation.indexDatasets(session, DATASETS);
    }

    cases = select(cases, session.setting("RAG_EVALUATION_ABLATION_CASES", ""),
        session.setting("RAG_EVALUATION_ABLATION_REPEATS", "1"));

    List<CorrectiveEvaluation.Outcome> outcomes = new ArrayList<>();
    for (JsonNode item : cases) {
      session.pauseBetweenQuestions(1_500);
      long started = System.nanoTime();
      JsonNode response = session.query(endpoint, item.path("question").asText(), true);
      long millis = (System.nanoTime() - started) / 1_000_000;
      outcomes.add(CorrectiveEvaluation.outcome(item, response, millis));
    }
    // Repeated runs of one arm are labelled (RAG_EVALUATION_ABLATION_RUN=1, 2, ...) so each keeps its own report.
    String run = runLabel(session.setting("RAG_EVALUATION_ABLATION_RUN", ""));
    ObjectNode report = report(arm, endpoint, session.usageRunId(), outcomes, set);
    report.put("run", run);
    report.put("marksVersions", CorrectiveEvaluation.marksVersions(session));
    Path reportPath = reportPath(arm, run, set);
    Files.createDirectories(reportPath.getParent());
    Files.writeString(reportPath, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    System.out.println("Ablation report for " + arm + ": " + reportPath.toAbsolutePath());
    System.out.println(report.path("summary").toPrettyString());
    assertFalse(outcomes.isEmpty(), "The ablation report must contain the shared fixture questions.");
  }

  /** The cases whose id matches {@code pattern} (blank for all), the whole selection {@code repeats} times over. */
  static List<JsonNode> select(List<JsonNode> cases, String pattern, String repeats) {
    if (!repeats.strip().matches("[1-9]|1[0-9]|20")) {
      throw new IllegalArgumentException("RAG_EVALUATION_ABLATION_REPEATS must be a number from 1 to 20.");
    }
    List<JsonNode> chosen = pattern.isBlank() ? cases
        : cases.stream().filter(item -> item.path("id").asText().matches(pattern.strip())).toList();
    if (chosen.isEmpty()) throw new IllegalArgumentException("RAG_EVALUATION_ABLATION_CASES matches no case.");
    List<JsonNode> result = new ArrayList<>();
    for (int i = 0; i < Integer.parseInt(repeats.strip()); i++) result.addAll(chosen);
    return result;
  }

  static String requireArm(String arm) {
    String normalized = arm == null ? "" : arm.strip().toUpperCase(Locale.ROOT);
    if (!ARMS.contains(normalized)) {
      throw new IllegalArgumentException("RAG_EVALUATION_ABLATION_ARM must be one of " + ARMS + ".");
    }
    return normalized;
  }

  static void verifyDeploymentArm(String selected, String deployed) {
    if (!selected.equals(deployed)) {
      String active = deployed.isBlank() ? "no active arm" : deployed;
      throw new IllegalStateException("The runner selected " + selected + " but the deployment reported " + active + ".");
    }
  }

  static String endpoint(String arm) {
    return "A4".equals(requireArm(arm)) ? "/api/agent/query" : "/api/query";
  }

  /** A run label of digits, or empty for a single unlabelled run. */
  static String runLabel(String value) {
    String label = value == null ? "" : value.strip();
    if (!label.isEmpty() && !label.matches("[0-9]{1,3}")) {
      throw new IllegalArgumentException("RAG_EVALUATION_ABLATION_RUN must be a run number such as 1, 2 or 3.");
    }
    return label;
  }

  static Path reportPath(String arm, String run) {
    String label = runLabel(run);
    return label.isEmpty() ? reportPath(arm)
        : Path.of("target", "ablation-" + requireArm(arm) + "-r" + label + "-report.json");
  }

  static String requireSet(String value) {
    String set = value == null || value.isBlank() ? "hard" : value.strip().toLowerCase(Locale.ROOT);
    if (!SETS.contains(set)) {
      throw new IllegalArgumentException("RAG_EVALUATION_ABLATION_SET must be one of " + SETS + ".");
    }
    return set;
  }

  /** The hard set keeps its report names; the grounding set writes to its own folder. */
  static Path reportPath(String arm, String run, String set) {
    Path path = reportPath(arm, run);
    return "grounding".equals(requireSet(set)) ? Path.of("target", "ablation-grounding").resolve(path.getFileName())
        : path;
  }

  /** grounding-v1's documents, rendered for {@link #GROUNDING_PROJECT}, by document id. */
  static java.util.Map<String, String> groundingDocuments() {
    java.util.Map<String, String> documents = new java.util.LinkedHashMap<>();
    for (var document : AbstentionEvaluation.documents(GROUNDING_PROJECT)) {
      documents.put(document.id(), document.content());
    }
    return documents;
  }

  /** grounding-v1's cases with rendered questions, in the shape the corrective scorer reads. */
  static List<JsonNode> groundingCases() {
    List<JsonNode> cases = new ArrayList<>();
    for (var scenario : AbstentionEvaluation.scenarios(GROUNDING_PROJECT, "ABSENT")) {
      ObjectNode item = JSON.createObjectNode();
      item.put("id", scenario.id());
      item.put("category", scenario.category());
      item.put("question", scenario.question());
      item.put("negative", scenario.negative());
      ArrayNode required = item.putArray("required");
      scenario.required().forEach(required::add);
      cases.add(item);
    }
    return cases;
  }

  static Path reportPath(String arm) {
    return Path.of("target", "ablation-" + requireArm(arm) + "-report.json");
  }

  static ObjectNode report(String arm, String endpoint, String usageRunId, List<CorrectiveEvaluation.Outcome> outcomes) {
    return report(arm, endpoint, usageRunId, outcomes, "hard");
  }

  static ObjectNode report(String arm, String endpoint, String usageRunId, List<CorrectiveEvaluation.Outcome> outcomes,
      String set) {
    ObjectNode report = JSON.createObjectNode();
    report.put("arm", requireArm(arm));
    report.put("endpoint", endpoint);
    report.put("usageRunId", usageRunId);
    report.put("set", requireSet(set));
    ArrayNode datasets = report.putArray("datasets");
    if ("grounding".equals(requireSet(set))) {
      datasets.add("grounding");
    } else {
      DATASETS.forEach(name -> datasets.add(name.replace("-grounding-v1.json", "")));
    }
    ArrayNode cases = report.putArray("cases");
    outcomes.forEach(outcome -> cases.add(JSON.valueToTree(outcome)));
    ObjectNode summary = report.putObject("summary");
    summary.put("questions", outcomes.size());
    summary.put("correct", outcomes.stream().filter(CorrectiveEvaluation.Outcome::correct).count());
    summary.put("abstained", outcomes.stream().filter(CorrectiveEvaluation.Outcome::abstained).count());
    summary.put("searchedAgain", outcomes.stream().filter(CorrectiveEvaluation.Outcome::searchedAgain).count());
    // The retry (and so arm R's prompt) only runs after the grounding check rejects a first answer.
    summary.put("groundingRetries", outcomes.stream().filter(o -> o.groundingRetry() != null).count());
    summary.put("groundingRetriesAccepted",
        outcomes.stream().filter(o -> "ACCEPTED".equals(o.groundingRetry())).count());
    ObjectNode presets = summary.putObject("presets");
    outcomes.stream().filter(o -> o.preset() != null)
        .collect(java.util.stream.Collectors.groupingBy(CorrectiveEvaluation.Outcome::preset,
            java.util.TreeMap::new, java.util.stream.Collectors.counting()))
        .forEach(presets::put);
    List<Long> millis = outcomes.stream().map(CorrectiveEvaluation.Outcome::millis).toList();
    summary.put("p50Millis", AblationComparison.percentile(millis, 50));
    summary.put("p95Millis", AblationComparison.percentile(millis, 95));
    return report;
  }
}
