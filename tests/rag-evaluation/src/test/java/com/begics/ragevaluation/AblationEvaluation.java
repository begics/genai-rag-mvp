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

/** Exploratory one-arm-at-a-time report over the shared corrective fixture; no corrective pass threshold is applied. */
final class AblationEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String DATASET = "/golden/corrective-grounding-v1.json";
  private static final List<String> ARMS = List.of("A0", "A1", "A2", "A3", "A4");

  private AblationEvaluation() {}

  static void run(RagEvaluationSession session) throws IOException {
    if (!"true".equalsIgnoreCase(session.setting("RAG_EVALUATION_ABLATION_ENABLED", "false"))) {
      throw new IllegalStateException("Set RAG_EVALUATION_ABLATION_ENABLED=true only on the evaluation deployment.");
    }
    String arm = requireArm(session.setting("RAG_EVALUATION_ABLATION_ARM", ""));
    verifyDeploymentArm(arm, session.activeAblationArm());
    String endpoint = endpoint(arm);
    JsonNode dataset;
    try (var input = AblationEvaluation.class.getResourceAsStream(DATASET)) {
      if (input == null) throw new IllegalStateException("Missing shared ablation dataset: " + DATASET);
      dataset = JSON.readTree(input);
    }
    for (JsonNode document : dataset.path("documents")) {
      session.indexText("ablation-" + document.path("id").asText() + ".txt", document.path("content").asText());
    }

    List<CorrectiveEvaluation.Outcome> outcomes = new ArrayList<>();
    for (JsonNode item : dataset.path("cases")) {
      session.pauseBetweenQuestions(1_500);
      long started = System.nanoTime();
      JsonNode response = session.query(endpoint, item.path("question").asText());
      long millis = (System.nanoTime() - started) / 1_000_000;
      outcomes.add(CorrectiveEvaluation.outcome(item, response, millis));
    }
    ObjectNode report = report(arm, endpoint, outcomes);
    Path reportPath = reportPath(arm);
    Files.createDirectories(reportPath.getParent());
    Files.writeString(reportPath, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    System.out.println("Ablation report for " + arm + ": " + reportPath.toAbsolutePath());
    System.out.println(report.path("summary").toPrettyString());
    assertFalse(outcomes.isEmpty(), "The ablation report must contain the shared fixture questions.");
  }

  static String requireArm(String arm) {
    String normalized = arm == null ? "" : arm.strip().toUpperCase(java.util.Locale.ROOT);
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

  static Path reportPath(String arm) {
    return Path.of("target", "ablation-" + requireArm(arm) + "-report.json");
  }

  static ObjectNode report(String arm, String endpoint, List<CorrectiveEvaluation.Outcome> outcomes) {
    ObjectNode report = JSON.createObjectNode();
    report.put("arm", requireArm(arm));
    report.put("endpoint", endpoint);
    report.put("dataset", "corrective-grounding-v1");
    ArrayNode cases = report.putArray("cases");
    outcomes.forEach(outcome -> cases.add(JSON.valueToTree(outcome)));
    ObjectNode summary = report.putObject("summary");
    summary.put("questions", outcomes.size());
    summary.put("correct", outcomes.stream().filter(CorrectiveEvaluation.Outcome::correct).count());
    summary.put("abstained", outcomes.stream().filter(CorrectiveEvaluation.Outcome::abstained).count());
    summary.put("searchedAgain", outcomes.stream().filter(CorrectiveEvaluation.Outcome::searchedAgain).count());
    summary.put("medianMillis", median(outcomes.stream().map(CorrectiveEvaluation.Outcome::millis).toList()));
    return report;
  }

  private static long median(List<Long> values) {
    if (values.isEmpty()) return 0;
    List<Long> sorted = values.stream().sorted().toList();
    return sorted.get(sorted.size() / 2);
  }
}