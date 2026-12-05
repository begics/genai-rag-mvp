package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Sequential end-to-end tail-latency gate, not a concurrency/capacity benchmark. */
final class P99Evaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  record Config(int samples, Map<String, Double> limitsMillis, BigDecimal maxChf, long timeoutMillis) {}
  record Sample(String cohort, double elapsedMillis, boolean successful) {}
  record Result(int samples, int failures, double p99Millis, double limitMillis, boolean passed) {}

  static Config config(Map<String, String> env) {
    if (!"preprod_test".equals(env.get("RAG_EVAL_TARGET"))
        || !"true".equals(env.get("RAG_P99_ALLOW_PAID"))) {
      throw new IllegalArgumentException("p99 requires preprod_test and RAG_P99_ALLOW_PAID=true");
    }
    int samples = Integer.parseInt(env.getOrDefault("RAG_P99_SAMPLES", "1000"));
    if (samples < 1000 || samples > 10000) throw new IllegalArgumentException("Require 1000–10000 samples per cohort");
    Map<String, Double> limits = new LinkedHashMap<>();
    for (String cohort : List.of("cached", "generated", "agent")) {
      double limit = Double.parseDouble(required(env, "RAG_P99_" + cohort.toUpperCase(java.util.Locale.ROOT) + "_MS"));
      if (!Double.isFinite(limit) || limit <= 0) throw new IllegalArgumentException("Invalid p99 limit");
      limits.put(cohort, limit);
    }
    BigDecimal maxChf = new BigDecimal(required(env, "RAG_P99_MAX_CHF"));
    long timeout = Long.parseLong(required(env, "RAG_P99_TIMEOUT_MS"));
    if (maxChf.signum() <= 0 || timeout <= limits.values().stream().mapToDouble(Double::doubleValue).max().orElseThrow()
        || timeout > 600000) throw new IllegalArgumentException("Require positive budget and timeout above all limits, at most 600000ms");
    return new Config(samples, Map.copyOf(limits), maxChf, timeout);
  }

  private static String required(Map<String, String> env, String key) {
    String value = env.get(key);
    if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + key);
    return value;
  }

  static Map<String, Result> results(Config config, List<Sample> samples, boolean complete) {
    Map<String, Result> results = new LinkedHashMap<>();
    for (String cohort : List.of("cached", "generated", "agent")) {
      List<Sample> group = samples.stream().filter(sample -> cohort.equals(sample.cohort())).toList();
      List<Double> times = group.stream().map(Sample::elapsedMillis).sorted().toList();
      boolean valid = times.stream().allMatch(time -> Double.isFinite(time) && time >= 0);
      double p99 = times.isEmpty() || !valid ? 0 : times.get((int) Math.ceil(times.size() * .99) - 1);
      int failures = (int) group.stream().filter(sample -> !sample.successful()).count();
      double limit = config.limitsMillis().get(cohort);
      results.put(cohort, new Result(group.size(), failures, p99, limit,
          complete && valid && group.size() == config.samples() && failures == 0 && p99 <= limit));
    }
    return results;
  }

  static void checkBudget(JsonNode usage, BigDecimal maxChf) {
    JsonNode totals = usage.path("totals");
    for (String field : List.of("unknownUsage", "unknownCost", "inFlight")) {
      if (!totals.path(field).isIntegralNumber() || totals.path(field).asLong() != 0) {
        throw new IllegalStateException("Unknown cost/usage or provider calls still in flight");
      }
    }
    if (!usage.path("unfinishedJobs").isIntegralNumber() || usage.path("unfinishedJobs").asLong() != 0
        || !totals.path("estimatedChf").isNumber()
        || totals.path("estimatedChf").decimalValue().signum() < 0
        || totals.path("estimatedChf").decimalValue().compareTo(maxChf) >= 0) {
      throw new IllegalStateException("p99 budget unknown/exhausted or unfinished jobs");
    }
  }

  static boolean validAnswer(JsonNode answer, String code, String filename, String cohort) {
    JsonNode metadata = answer.path("executionMetadata");
    boolean cited = false;
    for (JsonNode source : answer.path("sources")) {
      if (filename.equals(source.path("source").asText())) cited = true;
    }
    return code.equals(answer.path("answer").asText().strip()) && cited
        && !metadata.path("answerModelId").asText().isBlank()
        && !metadata.path("groundingModelId").asText().isBlank()
        && metadata.path("answerCacheHit").isBoolean()
        && metadata.path("answerCacheHit").asBoolean() == "cached".equals(cohort)
        && (!"agent".equals(cohort) || !metadata.path("plannerModelId").asText().isBlank());
  }

  static void run(RagEvaluationSession session, Config config) throws IOException {
    List<Sample> samples = new ArrayList<>();
    List<Map<String, Object>> records = new ArrayList<>();
    boolean complete = false;
    String project = "TAIL-" + UUID.randomUUID();
    String code = "CODE-" + UUID.randomUUID().toString().substring(0, 8);
    String filename = "p99-" + UUID.randomUUID() + ".txt";
    JsonNode usage = JSON.createObjectNode();
    String phase = "INITIAL_BUDGET";
    try {
      usage = session.currentUsageReport();
      checkBudget(usage, config.maxChf());
      phase = "FIXTURE_INDEXING";
      session.uploadAndIndex(new RagEvaluationSession.Upload(filename, "text/plain",
          ("Synthetic fixture. Project " + project + " reference code: " + code + ".")
              .getBytes(StandardCharsets.UTF_8)));
      String question = "What is the reference code of " + project
          + "? Return only the exact code, no explanation.";
      for (int index = 0; index < config.samples(); index++) {
        // Pair a generated answer with its immediate cache hit, avoiding TTL-expiry bias.
        for (String cohort : List.of("generated", "cached", "agent")) {
          phase = "BUDGET_CHECK";
          usage = session.currentUsageReport();
          checkBudget(usage, config.maxChf());
          String prompt = question + "\nRequest label "
              + ("agent".equals(cohort) ? "agent" : "direct") + "-" + index
              + ". This label is not a fact to answer.";
          String path = "agent".equals(cohort) ? "/api/agent/query/stream" : "/api/query/stream";
          long started = System.nanoTime();
          phase = "REQUEST_" + cohort.toUpperCase(java.util.Locale.ROOT);
          try {
            JsonNode profile = session.profiledStreamOnce(path, JSON.createObjectNode().put("question", prompt),
                config.timeoutMillis());
            JsonNode answer = ModelComparisonEvaluation.streamResult(profile.path("text").asText());
            if (!profile.path("elapsedMillis").isNumber()) throw new IllegalStateException("Missing latency");
            double elapsed = profile.path("elapsedMillis").asDouble();
            if (!validAnswer(answer, code, filename, cohort)) {
              throw new AssertionError("Answer, citation or cohort provenance did not match");
            }
            samples.add(new Sample(cohort, elapsed, true));
            records.add(Map.of("cohort", cohort, "elapsedMillis", elapsed, "successful", true,
                "executionMetadata", answer.path("executionMetadata")));
          } catch (RuntimeException | AssertionError failure) {
            double elapsed = (System.nanoTime() - started) / 1_000_000.0;
            samples.add(new Sample(cohort, elapsed, false));
            records.add(Map.of("cohort", cohort, "elapsedMillis", elapsed, "successful", false,
                "failureType", failure.getClass().getName()));
            throw failure;
          }
        }
      }
      usage = session.currentUsageReport();
      phase = "FINAL_BUDGET";
      checkBudget(usage, config.maxChf());
      complete = true;
    } catch (RuntimeException | AssertionError failure) {
      records.add(Map.of("runFailureType", failure.getClass().getName(), "phase", phase,
          "message", "Gate aborted; incomplete runs cannot pass. Inspect the test failure and usage report."));
      throw failure;
    } finally {
      Path output = Path.of(System.getProperty("rag.evaluation.output-directory", "tests/results"))
          .resolve("p99-" + UUID.randomUUID() + ".json");
      Files.createDirectories(output.getParent());
      Map<String, Result> result = results(config, samples, complete);
      JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(),
          Map.of("complete", complete, "passed", result.values().stream().allMatch(Result::passed),
              "config", config, "concurrency", 1, "percentileMethod", "nearest-rank",
              "results", result, "records", records, "usage", usage));
      System.out.println("p99 gate report: " + output);
    }
    if (results(config, samples, complete).values().stream().anyMatch(result -> !result.passed())) {
      throw new AssertionError("p99 gate failed; inspect report");
    }
  }
}
