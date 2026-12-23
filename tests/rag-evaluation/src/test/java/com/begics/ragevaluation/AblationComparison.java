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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compares the ablation reports: per arm the correct answers of each run, how many questions changed between its runs,
 * abstention precision, grounding retries, latency and cost; and for each step between arms a paired comparison per
 * question (the share of runs answering it correctly before and after) with an exact two-sided sign test. With one run
 * per arm the sign test is the exact McNemar test. Each step is also reported on the questions whose answer preset
 * differs between the two arms (for A3 → D: the questions the router sent to FAST or DEEP). Run with
 * {@code sh scripts/testing/ablation-compare.sh} after the arms have run; it makes no provider calls.
 */
public final class AblationComparison {
  private static final ObjectMapper JSON = new ObjectMapper();
  /** Each main step, the side arms against A3, and the whole pipeline against the baseline. */
  static final List<List<String>> STEPS = List.of(List.of("A0", "A1"), List.of("A1", "A2"), List.of("A2", "A3"),
      List.of("A3", "A4"), List.of("A3", "H"), List.of("A3", "R"), List.of("A3", "D"),
      List.of("A0", "A3"));

  private AblationComparison() {}

  /**
   * One run of one arm; {@code chf} and {@code calls} are null when its usage report is missing, {@code presetById}
   * holds the answer preset each question ran with (empty for reports written before presets were recorded).
   */
  record Arm(String arm, String run, int questions, long correct, long abstained, double abstentionPrecision,
             long p50Millis, long p95Millis, Double chf, Long calls, Map<String, Boolean> correctById,
             long groundingRetries, long groundingRetriesAccepted, Map<String, String> presetById) {}

  /** All runs of one arm. {@code unstable}: questions answered correctly in some of its runs but not in all. */
  record ArmSummary(String arm, List<Arm> runs, double meanCorrect, int unstable) {}

  /**
   * A paired step, per question: right in every run of both arms ({@code both}), right more often after
   * ({@code onlyTo}), more often before ({@code onlyFrom}), never in either ({@code neither}), or equally often but not
   * always ({@code mixed}); with the exact two-sided sign test on the questions that changed. {@code routed} is the same
   * comparison on the questions whose answer preset differs between the arms, or null if there are none.
   */
  record Step(String from, String to, int paired, int both, int onlyFrom, int onlyTo, int neither, int mixed,
              double pValue, double fromMean, double toMean, Step routed) {}

  public static void main(String[] args) throws IOException {
    Path reports = Path.of(args.length > 0 ? args[0] : "tests/rag-evaluation/target");
    Path usage = Path.of(args.length > 1 ? args[1] : "tests/results/usage");
    List<Arm> runs = new ArrayList<>();
    try (Stream<Path> files = Files.list(reports)) {
      for (Path file : files.filter(f -> f.getFileName().toString().matches("ablation-[A-Z0-9]+(-r[0-9]+)?-report\\.json"))
          .sorted().toList()) {
        runs.add(arm(JSON.readTree(file.toFile()), usage));
      }
    }
    if (runs.isEmpty()) throw new IllegalStateException("No ablation-*-report.json in " + reports.toAbsolutePath());
    List<ArmSummary> arms = summaries(runs);
    List<Step> steps = steps(arms);
    Files.writeString(reports.resolve("ablation-comparison.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(compare(arms, steps)));
    String table = markdown(arms, steps);
    Files.writeString(reports.resolve("ablation-comparison.md"), table);
    System.out.println(table);
  }

  static Arm arm(JsonNode report, Path usageDir) throws IOException {
    Map<String, Boolean> correct = new LinkedHashMap<>();
    Map<String, String> presets = new LinkedHashMap<>();
    List<Long> millis = new ArrayList<>();
    long abstained = 0;
    long rightAbstentions = 0;
    long retries = 0;
    long retriesAccepted = 0;
    for (JsonNode item : report.path("cases")) {
      String retry = item.path("groundingRetry").asText("");
      if (!retry.isEmpty() && !"null".equals(retry)) retries++;
      if ("ACCEPTED".equals(retry)) retriesAccepted++;
      String id = item.path("id").asText();
      correct.put(id, item.path("correct").asBoolean());
      String preset = item.path("preset").asText("");
      if (!preset.isEmpty() && !"null".equals(preset)) presets.put(id, preset);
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
    return new Arm(report.path("arm").asText(), report.path("run").asText(""), correct.size(),
        correct.values().stream().filter(Boolean::booleanValue).count(), abstained,
        abstained == 0 ? 1.0 : (double) rightAbstentions / abstained, percentile(millis, 50), percentile(millis, 95),
        chf, calls, correct, retries, retriesAccepted, presets);
  }

  /** Groups runs by arm, in the order the arms first appear. */
  static List<ArmSummary> summaries(List<Arm> runs) {
    Map<String, List<Arm>> byArm = runs.stream()
        .collect(Collectors.groupingBy(Arm::arm, LinkedHashMap::new, Collectors.toList()));
    List<ArmSummary> summaries = new ArrayList<>();
    byArm.forEach((name, armRuns) -> {
      Set<String> ids = new LinkedHashSet<>();
      armRuns.forEach(run -> ids.addAll(run.correctById().keySet()));
      int unstable = (int) ids.stream().filter(id -> {
        Set<Boolean> outcomes = armRuns.stream().map(run -> run.correctById().get(id))
            .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        return outcomes.size() > 1;
      }).count();
      double mean = armRuns.stream().mapToLong(Arm::correct).average().orElse(0);
      summaries.add(new ArmSummary(name, List.copyOf(armRuns), mean, unstable));
    });
    return summaries;
  }

  static List<Step> steps(List<ArmSummary> arms) {
    Map<String, ArmSummary> byName = new LinkedHashMap<>();
    arms.forEach(arm -> byName.put(arm.arm(), arm));
    List<Step> steps = new ArrayList<>();
    for (List<String> step : STEPS) {
      ArmSummary from = byName.get(step.get(0));
      ArmSummary to = byName.get(step.get(1));
      if (from != null && to != null) steps.add(step(from, to));
    }
    return steps;
  }

  /** A single run against a single run (the exact McNemar test). */
  static Step step(Arm from, Arm to) {
    return step(new ArmSummary(from.arm(), List.of(from), from.correct(), 0),
        new ArmSummary(to.arm(), List.of(to), to.correct(), 0));
  }

  static Step step(ArmSummary from, ArmSummary to) {
    Set<String> paired = new LinkedHashSet<>(questionIds(from));
    paired.retainAll(questionIds(to));
    Step all = step(from, to, paired);
    Set<String> routed = new LinkedHashSet<>();
    for (String id : paired) {
      Set<String> before = presets(from, id);
      Set<String> after = presets(to, id);
      if (!before.isEmpty() && !after.isEmpty() && !before.equals(after)) routed.add(id);
    }
    Step routedStep = routed.isEmpty() ? null : step(from, to, routed);
    return new Step(all.from(), all.to(), all.paired(), all.both(), all.onlyFrom(), all.onlyTo(), all.neither(),
        all.mixed(), all.pValue(), all.fromMean(), all.toMean(), routedStep);
  }

  private static Step step(ArmSummary from, ArmSummary to, Set<String> ids) {
    int both = 0;
    int onlyFrom = 0;
    int onlyTo = 0;
    int neither = 0;
    int mixed = 0;
    double fromCorrect = 0;
    double toCorrect = 0;
    for (String id : ids) {
      double before = rate(from, id);
      double after = rate(to, id);
      fromCorrect += before;
      toCorrect += after;
      if (after > before) onlyTo++;
      else if (before > after) onlyFrom++;
      else if (before == 1.0) both++;
      else if (before == 0.0) neither++;
      else mixed++;
    }
    return new Step(from.arm(), to.arm(), ids.size(), both, onlyFrom, onlyTo, neither, mixed,
        mcNemarExact(onlyFrom, onlyTo), fromCorrect, toCorrect, null);
  }

  private static Set<String> questionIds(ArmSummary arm) {
    Set<String> ids = new LinkedHashSet<>();
    arm.runs().forEach(run -> ids.addAll(run.correctById().keySet()));
    return ids;
  }

  /** The share of the arm's runs that answered the question correctly. */
  private static double rate(ArmSummary arm, String id) {
    long asked = 0;
    long right = 0;
    for (Arm run : arm.runs()) {
      Boolean correct = run.correctById().get(id);
      if (correct == null) continue;
      asked++;
      if (correct) right++;
    }
    return asked == 0 ? 0 : (double) right / asked;
  }

  private static Set<String> presets(ArmSummary arm, String id) {
    Set<String> presets = new LinkedHashSet<>();
    arm.runs().forEach(run -> {
      String preset = run.presetById().get(id);
      if (preset != null) presets.add(preset);
    });
    return presets;
  }

  /** Two-sided exact McNemar (sign) test: a binomial test of the changed pairs against one half. */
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

  static ObjectNode compare(List<ArmSummary> arms, List<Step> steps) {
    ObjectNode comparison = JSON.createObjectNode();
    ArrayNode armNodes = comparison.putArray("arms");
    for (ArmSummary summary : arms) {
      ObjectNode node = armNodes.addObject();
      node.put("arm", summary.arm());
      node.put("runs", summary.runs().size());
      node.put("meanCorrect", summary.meanCorrect());
      node.put("unstableQuestions", summary.unstable());
      ArrayNode runNodes = node.putArray("perRun");
      for (Arm arm : summary.runs()) {
        ObjectNode run = runNodes.addObject();
        run.put("run", arm.run());
        run.put("questions", arm.questions());
        run.put("correct", arm.correct());
        run.put("abstained", arm.abstained());
        run.put("abstentionPrecision", arm.abstentionPrecision());
        run.put("p50Millis", arm.p50Millis());
        run.put("p95Millis", arm.p95Millis());
        if (arm.chf() == null) run.putNull("chf"); else run.put("chf", arm.chf());
        if (arm.calls() == null) run.putNull("calls"); else run.put("calls", arm.calls());
        run.put("groundingRetries", arm.groundingRetries());
        run.put("groundingRetriesAccepted", arm.groundingRetriesAccepted());
      }
    }
    comparison.set("steps", JSON.valueToTree(steps));
    return comparison;
  }

  static String markdown(List<ArmSummary> arms, List<Step> steps) {
    StringBuilder out = new StringBuilder("| Arm | Runs | Correct per run | Mean | Questions | Changed between runs "
        + "| Abstention precision | Retries (accepted) | p50 ms | p95 ms | CHF | Calls |\n")
        .append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
    for (ArmSummary summary : arms) {
      List<Arm> runs = summary.runs();
      String perRun = runs.stream().map(run -> Long.toString(run.correct())).collect(Collectors.joining(", "));
      double precision = runs.stream().mapToDouble(Arm::abstentionPrecision).average().orElse(1.0);
      long retries = runs.stream().mapToLong(Arm::groundingRetries).sum();
      long accepted = runs.stream().mapToLong(Arm::groundingRetriesAccepted).sum();
      long p50 = percentile(runs.stream().map(Arm::p50Millis).toList(), 50);
      long p95 = percentile(runs.stream().map(Arm::p95Millis).toList(), 50);
      boolean costKnown = runs.stream().allMatch(run -> run.chf() != null);
      String chf = costKnown
          ? String.format(Locale.ROOT, "%.4f", runs.stream().mapToDouble(Arm::chf).sum()) : "–";
      String calls = runs.stream().allMatch(run -> run.calls() != null)
          ? Long.toString(runs.stream().mapToLong(Arm::calls).sum()) : "–";
      out.append(String.format(Locale.ROOT, "| %s | %d | %s | %.1f | %d | %d | %.2f | %d (%d) | %d | %d | %s | %s |%n",
          summary.arm(), runs.size(), perRun, summary.meanCorrect(), runs.getFirst().questions(), summary.unstable(),
          precision, retries, accepted, p50, p95, chf, calls));
    }
    out.append("\nPer arm: p50 and p95 are the median over its runs; CHF and calls are totals over its runs.\n");
    out.append("\n| Step | Questions | Right in both | Better after | Worse after | Neither | Mixed | Sign test p |\n")
        .append("|---|---|---|---|---|---|---|---|\n");
    for (Step step : steps) {
      appendStep(out, step.from() + " → " + step.to(), step);
    }
    List<Step> routed = steps.stream().filter(step -> step.routed() != null).toList();
    if (!routed.isEmpty()) {
      out.append("\nOn the questions whose answer preset differs between the two arms:\n\n")
          .append("| Step | Questions | Right in both | Better after | Worse after | Neither | Mixed | Sign test p |\n")
          .append("|---|---|---|---|---|---|---|---|\n");
      for (Step step : routed) {
        appendStep(out, step.from() + " → " + step.to() + " (preset changed)", step.routed());
      }
    }
    return out.toString();
  }

  private static void appendStep(StringBuilder out, String label, Step step) {
    out.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %d | %.3f |%n", label, step.paired(),
        step.both(), step.onlyTo(), step.onlyFrom(), step.neither(), step.mixed(), step.pValue()));
  }
}
