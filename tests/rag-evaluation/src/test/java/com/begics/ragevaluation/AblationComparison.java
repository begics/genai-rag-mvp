package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Compares the per-arm ablation reports: correctness, abstention precision, p50/p95 latency and cost per arm, and for
 * each step between arms an exact McNemar test on the questions both arms answered (paired, same questions). Run with
 * {@code sh scripts/testing/ablation-compare.sh} after the arms have run; it makes no provider calls.
 */
public final class AblationComparison {
  private static final ObjectMapper JSON = new ObjectMapper();
  /** Each main step, the side arms against A3, and the whole pipeline against the baseline. */
  static final List<List<String>> STEPS = List.of(List.of("A0", "A1"), List.of("A1", "A2"), List.of("A2", "A3"),
      List.of("A3", "A4"), List.of("A3", "H"), List.of("A3", "R"), List.of("A3", "D"),
      List.of("A0", "A3"));

  private AblationComparison() {}

  /** One arm's results; {@code chf} and {@code calls} are null when its usage report is missing. */
  record Arm(String arm, int questions, long correct, long abstained, double abstentionPrecision, long p50Millis,
             long p95Millis, Double chf, Long calls, Map<String, Boolean> correctById, long groundingRetries,
             long groundingRetriesAccepted) {}

  /** A paired step: questions right in both, only before, only after, in neither; and the exact McNemar p-value. */
  record Step(String from, String to, int paired, int both, int onlyFrom, int onlyTo, int neither, double pValue) {}

  public static void main(String[] args) throws IOException {
    Path reports = Path.of(args.length > 0 ? args[0] : "tests/rag-evaluation/target");
    Path usage = Path.of(args.length > 1 ? args[1] : "tests/results/usage");
    List<Arm> arms = new ArrayList<>();
    try (Stream<Path> files = Files.list(reports)) {
      for (Path file : files.filter(f -> f.getFileName().toString().matches("ablation-[A-Z0-9]+-report\\.json"))
          .sorted().toList()) {
        arms.add(arm(JSON.readTree(file.toFile()), usage));
      }
    }
    if (arms.isEmpty()) throw new IllegalStateException("No ablation-*-report.json in " + reports.toAbsolutePath());
    ObjectNode comparison = compare(arms);
    Files.writeString(reports.resolve("ablation-comparison.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(comparison));
    String table = markdown(arms, steps(arms));
    Files.writeString(reports.resolve("ablation-comparison.md"), table);
    System.out.println(table);
  }

  static Arm arm(JsonNode report, Path usageDir) throws IOException {
    Map<String, Boolean> correct = new LinkedHashMap<>();
    List<Long> millis = new ArrayList<>();
    long abstained = 0;
    long rightAbstentions = 0;
    long retries = 0;
    long retriesAccepted = 0;
    for (JsonNode item : report.path("cases")) {
      String retry = item.path("groundingRetry").asText("");
      if (!retry.isEmpty() && !"null".equals(retry)) retries++;
      if ("ACCEPTED".equals(retry)) retriesAccepted++;
      correct.put(item.path("id").asText(), item.path("correct").asBoolean());
      millis.add(item.path("millis").asLong());
      if (item.path("abstained").asBoolean()) {
        abstained++;
        if (item.path("negative").asBoolean()) rightAbstentions++;
      }
    }
    Double chf = null;
    Long calls = null;
    String runId = report.path("usageRunId").asText("");
    Path usage = usageDir.resolve(runId + "-ablation-live.json");
    if (!runId.isBlank() && Files.isRegularFile(usage)) {
      JsonNode totals = JSON.readTree(usage.toFile()).path("suite").path("totals");
      chf = totals.path("estimatedChf").asDouble();
      calls = totals.path("calls").asLong();
    }
    return new Arm(report.path("arm").asText(), correct.size(),
        correct.values().stream().filter(Boolean::booleanValue).count(), abstained,
        abstained == 0 ? 1.0 : (double) rightAbstentions / abstained, percentile(millis, 50), percentile(millis, 95),
        chf, calls, correct, retries, retriesAccepted);
  }

  static List<Step> steps(List<Arm> arms) {
    Map<String, Arm> byName = new LinkedHashMap<>();
    arms.forEach(arm -> byName.put(arm.arm(), arm));
    List<Step> steps = new ArrayList<>();
    for (List<String> step : STEPS) {
      Arm from = byName.get(step.get(0));
      Arm to = byName.get(step.get(1));
      if (from != null && to != null) steps.add(step(from, to));
    }
    return steps;
  }

  static Step step(Arm from, Arm to) {
    int both = 0;
    int onlyFrom = 0;
    int onlyTo = 0;
    int neither = 0;
    for (var entry : from.correctById().entrySet()) {
      Boolean after = to.correctById().get(entry.getKey());
      if (after == null) continue;
      boolean before = entry.getValue();
      if (before && after) both++;
      else if (before) onlyFrom++;
      else if (after) onlyTo++;
      else neither++;
    }
    return new Step(from.arm(), to.arm(), both + onlyFrom + onlyTo + neither, both, onlyFrom, onlyTo, neither,
        mcNemarExact(onlyFrom, onlyTo));
  }

  /** Two-sided exact McNemar test: a binomial test of the discordant pairs against one half. */
  static double mcNemarExact(int b, int c) {
    int n = b + c;
    if (n == 0) return 1.0;
    int k = Math.min(b, c);
    double term = Math.pow(0.5, n);
    double tail = 0;
    for (int i = 0; i <= k; i++) {
      tail += term;
      term = term * (n - i) / (i + 1);
    }
    return Math.min(1.0, 2 * tail);
  }

  /** Nearest-rank percentile; 0 for no values. */
  static long percentile(List<Long> values, int percent) {
    if (values.isEmpty()) return 0;
    List<Long> sorted = values.stream().sorted().toList();
    int rank = (int) Math.ceil(percent / 100.0 * sorted.size());
    return sorted.get(Math.max(0, Math.min(sorted.size(), rank) - 1));
  }

  static ObjectNode compare(List<Arm> arms) {
    ObjectNode comparison = JSON.createObjectNode();
    ArrayNode armNodes = comparison.putArray("arms");
    for (Arm arm : arms) {
      ObjectNode node = armNodes.addObject();
      node.put("arm", arm.arm());
      node.put("questions", arm.questions());
      node.put("correct", arm.correct());
      node.put("abstained", arm.abstained());
      node.put("abstentionPrecision", arm.abstentionPrecision());
      node.put("p50Millis", arm.p50Millis());
      node.put("p95Millis", arm.p95Millis());
      if (arm.chf() == null) node.putNull("chf"); else node.put("chf", arm.chf());
      if (arm.calls() == null) node.putNull("calls"); else node.put("calls", arm.calls());
      node.put("groundingRetries", arm.groundingRetries());
      node.put("groundingRetriesAccepted", arm.groundingRetriesAccepted());
    }
    comparison.set("steps", JSON.valueToTree(steps(arms)));
    return comparison;
  }

  static String markdown(List<Arm> arms, List<Step> steps) {
    // Retries: second answers after a rejected first one (accepted of run); arm R differs from A3 only there.
    StringBuilder out = new StringBuilder(
        "| Arm | Correct | Abstention precision | Retries (accepted) | p50 ms | p95 ms | CHF | Calls |\n")
        .append("|---|---|---|---|---|---|---|---|\n");
    for (Arm arm : arms) {
      out.append(String.format(Locale.ROOT, "| %s | %d of %d | %.2f | %d (%d) | %d | %d | %s | %s |%n", arm.arm(),
          arm.correct(), arm.questions(), arm.abstentionPrecision(), arm.groundingRetries(),
          arm.groundingRetriesAccepted(), arm.p50Millis(), arm.p95Millis(),
          arm.chf() == null ? "–" : String.format(Locale.ROOT, "%.4f", arm.chf()),
          arm.calls() == null ? "–" : arm.calls().toString()));
    }
    out.append("\n| Step | Paired | Right in both | Only before | Only after | Neither | McNemar p |\n")
        .append("|---|---|---|---|---|---|---|\n");
    for (Step step : steps) {
      out.append(String.format(Locale.ROOT, "| %s → %s | %d | %d | %d | %d | %d | %.3f |%n", step.from(), step.to(),
          step.paired(), step.both(), step.onlyFrom(), step.onlyTo(), step.neither(), step.pValue()));
    }
    return out.toString();
  }
}
