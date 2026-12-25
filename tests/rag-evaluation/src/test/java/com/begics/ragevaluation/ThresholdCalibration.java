package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * RQ2, offline: fits the corrective thresholds on a development split of the logged ablation questions and reports
 * how they do on the held-out split, next to the configured thresholds. Makes no provider calls.
 *
 * <p>The thresholds act on the first search's best reranker score: at or above {@code upper} the evidence is taken as
 * fitting without a model check; below {@code lower} as not fitting, again without a model check. The fit follows
 * the rule in {@code docs/corrective-rag-calibration.md}: {@code upper} just above the highest score of an uncovered
 * question, {@code lower} just below the lowest score of a correctly answered one. Questions whose first score is not
 * known (older reports, after a second search) are left out and counted.
 *
 * <p>Run {@code sh scripts/testing/threshold-calibration.sh [report folder]}; it reads the reports of the arms with the
 * corrective check (A2, A3, R, D, H) and writes {@code threshold-calibration.json} and {@code .md} next to them.
 */
public final class ThresholdCalibration {
  private static final ObjectMapper JSON = new ObjectMapper();
  static final List<String> CORRECTIVE_ARMS = List.of("A2", "A3", "R", "D", "H");
  static final double CONFIGURED_UPPER = 0.5;
  static final double CONFIGURED_LOWER = 0.01;

  private ThresholdCalibration() {}

  /** One logged answer: its case, whether it must be refused, whether it was right, the first search's best score. */
  record Observation(String id, boolean negative, boolean correct, Double firstScore) {}

  /** How a pair of thresholds treats a set of observations. */
  record Effect(double upper, double lower, int observations, int uncoveredSkippingCheck, int answeredCutOff,
                int checksSaved) {}

  record Result(int observations, int unknownScore, int dev, int test, Double fittedUpper, Double fittedLower,
                boolean overlap, Effect fittedOnTest, Effect configuredOnTest, Effect fittedOnDev) {}

  /** Stable across runs and machines: a case belongs to dev when the first byte of its hash is even. */
  static boolean dev(String id) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(("rq2-split-v1:" + id).getBytes(StandardCharsets.UTF_8));
      return (hash[0] & 1) == 0;
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static Result calibrate(List<Observation> all) {
    List<Observation> known = all.stream().filter(o -> o.firstScore() != null).toList();
    List<Observation> dev = known.stream().filter(o -> dev(o.id())).toList();
    List<Observation> test = known.stream().filter(o -> !dev(o.id())).toList();
    Double maxUncovered = dev.stream().filter(Observation::negative).map(Observation::firstScore)
        .max(Double::compare).orElse(null);
    Double minAnswered = dev.stream().filter(o -> !o.negative() && o.correct()).map(Observation::firstScore)
        .min(Double::compare).orElse(null);
    Double upper = maxUncovered == null ? null : roundUp(maxUncovered);
    Double lower = minAnswered == null ? null : roundDown(minAnswered);
    // Overlap: an uncovered question scored at least as high as a correctly answered one; the model check decides
    // between the two thresholds.
    boolean overlap = maxUncovered != null && minAnswered != null && maxUncovered >= minAnswered;
    double fittedUpper = upper == null ? CONFIGURED_UPPER : upper;
    // When the ranges are apart, lower may come out above upper; the upper rule is checked first, so lower is capped.
    double fittedLower = lower == null ? CONFIGURED_LOWER : Math.min(lower, fittedUpper);
    return new Result(all.size(), all.size() - known.size(), dev.size(), test.size(), upper, lower, overlap,
        effect(test, fittedUpper, fittedLower), effect(test, CONFIGURED_UPPER, CONFIGURED_LOWER),
        effect(dev, fittedUpper, fittedLower));
  }

  static Effect effect(List<Observation> observations, double upper, double lower) {
    int skipping = 0;
    int cutOff = 0;
    int saved = 0;
    for (Observation o : observations) {
      boolean above = o.firstScore() >= upper;
      boolean below = o.firstScore() < lower;
      if (above || below) saved++;
      if (above && o.negative()) skipping++;
      if (below && !o.negative() && o.correct()) cutOff++;
    }
    return new Effect(upper, lower, observations.size(), skipping, cutOff, saved);
  }

  /** Just above a score: the next step of 0.01 (two decimals), so the score itself still gets the model check. */
  static double roundUp(double score) {
    return BigDecimal.valueOf(score).setScale(2, RoundingMode.FLOOR).add(new BigDecimal("0.01")).doubleValue();
  }

  /** Just below a score: three decimals, rounded down, so the score itself still gets the model check. */
  static double roundDown(double score) {
    BigDecimal down = BigDecimal.valueOf(score).setScale(3, RoundingMode.FLOOR);
    if (down.doubleValue() == score) down = down.subtract(new BigDecimal("0.001"));
    return Math.max(0, down.doubleValue());
  }

  /** The first search's best score of a logged case, when it is known. */
  static Double firstScore(JsonNode item) {
    if (item.path("firstTopScore").isNumber()) return item.path("firstTopScore").asDouble();
    // Without a second search the final passages are the first search's.
    if (!item.path("searchedAgain").asBoolean(false) && item.path("topScore").isNumber()) {
      return item.path("topScore").asDouble();
    }
    return null;
  }

  static List<Observation> read(Path reports) throws IOException {
    List<Observation> observations = new ArrayList<>();
    try (Stream<Path> files = Files.list(reports)) {
      for (Path file : files.filter(f -> f.getFileName().toString().matches("ablation-[A-Z0-9]+(-r[0-9]+)?-report\\.json"))
          .sorted().toList()) {
        JsonNode report = JSON.readTree(file.toFile());
        if (!CORRECTIVE_ARMS.contains(report.path("arm").asText())) continue;
        for (JsonNode item : report.path("cases")) {
          observations.add(new Observation(item.path("id").asText(), item.path("negative").asBoolean(),
              item.path("correct").asBoolean(), firstScore(item)));
        }
      }
    }
    return observations;
  }

  static String markdown(Result result) {
    StringBuilder text = new StringBuilder("# Corrective threshold calibration (RQ2)\n\n");
    text.append(String.format(Locale.ROOT, "%d logged answers, %d without a known first score (left out); dev %d, "
        + "test %d.%n%n", result.observations(), result.unknownScore(), result.dev(), result.test()));
    text.append(String.format(Locale.ROOT, "Fitted on dev: upper %s, lower %s%s.%n%n", show(result.fittedUpper()),
        show(result.fittedLower()), result.overlap()
            ? " (the ranges overlap: an uncovered question scored above a correctly answered one, so the model check "
                + "decides between them)" : ""));
    text.append("| On test | upper | lower | Uncovered skipping the check | Answered cut off unchecked | Checks saved |\n");
    text.append("|---|---|---|---|---|---|\n");
    row(text, "fitted", result.fittedOnTest());
    row(text, "configured", result.configuredOnTest());
    return text.toString();
  }

  private static void row(StringBuilder text, String label, Effect effect) {
    text.append(String.format(Locale.ROOT, "| %s | %.3f | %.3f | %d of %d | %d | %d |%n", label, effect.upper(),
        effect.lower(), effect.uncoveredSkippingCheck(), effect.observations(), effect.answeredCutOff(),
        effect.checksSaved()));
  }

  private static String show(Double value) {
    return value == null ? "none (no case)" : String.format(Locale.ROOT, "%.3f", value);
  }

  public static void main(String[] args) throws IOException {
    Path reports = Path.of(args.length > 0 ? args[0] : "tests/rag-evaluation/target");
    Result result = calibrate(read(reports));
    ObjectNode json = JSON.valueToTree(result);
    Files.writeString(reports.resolve("threshold-calibration.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(json));
    String table = markdown(result);
    Files.writeString(reports.resolve("threshold-calibration.md"), table);
    System.out.print(table);
  }
}
