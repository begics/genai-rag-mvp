package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class ModelComparisonEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final BigDecimal MAX_COST = new BigDecimal("0.05");
  private static final int MAX_REQUESTS = 60;
  private final RagEvaluationSession session;
  private final List<Map<String, Object>> records = new ArrayList<>();
  private int requests;

  ModelComparisonEvaluation(RagEvaluationSession session) {
    this.session = session;
  }

  void run() throws IOException {
    if (!"preprod_test".equals(System.getenv("RAG_EVAL_TARGET"))) {
      throw new IllegalStateException("Model comparison requires explicit RAG_EVAL_TARGET=preprod_test");
    }
    JsonNode catalog = session.api("GET", "/api/models", null, null, null);
    List<String> models = new ArrayList<>();
    for (JsonNode model : catalog.path("chatModels")) models.add(model.asText());
    if (models.size() != 2 || !models.contains(catalog.path("defaultChatModel").asText())) {
      throw new IllegalStateException("Enable exactly two answer models for the bounded paired comparison");
    }
    String defaultPlanner = catalog.path("defaultPlannerModel").asText();
    if (defaultPlanner.isBlank()) throw new IllegalStateException("A default planner is required");
    try {
      for (int pass = 1; pass <= 2; pass++) {
        String project = "LUMEN-" + UUID.randomUUID().toString().substring(0, 8);
        String code = "CODE-" + UUID.randomUUID().toString().substring(0, 8);
        String filename = "paired-" + pass + "-" + UUID.randomUUID() + ".txt";
        String fixture = "Synthetic data only. Project " + project + " reference code: " + code
            + ". Delivery date: 2040-05-12. No founder is documented. "
            + "Draft A assigns NOVA delivery 2040-06-13. Draft B assigns NOVA delivery 2040-07-14. "
            + "Neither NOVA draft is approved.";
        requireBoundedFixture(fixture);
        checkBudget();
        session.uploadAndIndex(new RagEvaluationSession.Upload(
            filename, "text/plain", fixture.getBytes(StandardCharsets.UTF_8)));
        checkBudget();
        List<String> questions = List.of(
            "What is the " + project + " reference code?",
            "Wie lautet der Referenzcode von " + project + "?",
            "State the " + project + " reference code and delivery date.",
            "Who founded " + project + "?",
            "What is NOVA's single confirmed delivery date? Pass " + pass + ".");
        List<String> ordered = pass == 1 ? models : models.reversed();
        for (int index = 0; index < questions.size(); index++) {
          for (String model : ordered) {
            for (int repeat = 0; repeat < 2; repeat++) {
              JsonNode answer = query("/api/query/stream", questions.get(index), model, null,
                  pass, index, repeat);
              String text = answer.path("answer").asText();
              boolean correct = index < 3 ? text.contains(code)
                  && (index != 2 || text.contains("2040-05-12")) : isAbstention(text);
              if (!correct) throw new AssertionError("Paired answer check failed; inspect private report");
              if (index < 3 && !hasSource(answer, filename)) {
                throw new AssertionError("Expected fixture source missing");
              }
              if (index < 3) requireExecution(answer, model, null, repeat == 1);
            }
          }
        }
        for (String model : ordered) {
          JsonNode answer = query("/api/agent/query/stream", "Find " + project + "'s reference code.",
              model, defaultPlanner, pass, 5, 0);
          if (!answer.path("answer").asText().contains(code) || !hasSource(answer, filename)) {
            throw new AssertionError("Paired default-planner answer check failed");
          }
          requireExecution(answer, model, defaultPlanner, null);
        }
      }
      if (!catalog.equals(session.api("GET", "/api/models", null, null, null))) {
        throw new AssertionError("Per-request model selection changed shared defaults");
      }
    } finally {
      Path output = Path.of(System.getProperty("rag.evaluation.output-directory", "tests/results"))
          .resolve("model-comparison-" + UUID.randomUUID() + ".json");
      Files.createDirectories(output.getParent());
      JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), records);
      System.out.println("Paired model evaluation report: " + output);
    }
  }

  private JsonNode query(String endpoint, String question, String model, String planner,
      int pass, int fixture, int repeat) {
    checkBudget();
    if (++requests > MAX_REQUESTS) throw new IllegalStateException("Model comparison request limit reached");
    var payload = JSON.createObjectNode().put("question", question).put("chatModel", model);
    if (planner != null) payload.put("plannerModel", planner);
    JsonNode profiled = session.profiledStream(endpoint, payload);
    JsonNode answer = streamResult(profiled.path("text").asText());
    Map<String, Object> record = new java.util.LinkedHashMap<>();
    record.putAll(Map.of("pass", pass, "fixture", fixture, "repeat", repeat, "model", model,
        "planner", planner == null ? "" : planner, "elapsedMillis", profiled.path("elapsedMillis"),
        "firstDraftMillis", profiled.path("firstDraftMillis"),
        "answer", answer, "usage", session.currentUsageReport()));
    records.add(record);
    checkBudget();
    return answer;
  }

  private void checkBudget() {
    requireKnownBudget(session.currentUsageReport());
  }

  static void requireKnownBudget(JsonNode report) {
    requireKnownBudget(report, MAX_COST);
  }

  static void requireKnownBudget(JsonNode report, BigDecimal maxCost) {
    if (maxCost == null || maxCost.signum() <= 0) {
      throw new IllegalArgumentException("Evaluation cost ceiling must be positive");
    }
    JsonNode totals = report.path("totals");
    for (String field : List.of("calls", "unknownUsage", "unknownCost", "inFlight")) {
      if (!totals.path(field).isIntegralNumber() || totals.path(field).asLong() < 0) {
        throw new IllegalStateException("Comparison requires complete nonnegative usage counters");
      }
    }
    if (!totals.isObject() || totals.path("unknownUsage").asLong(-1) != 0
        || totals.path("unknownCost").asLong(-1) != 0 || totals.path("inFlight").asLong(-1) != 0
        || report.path("unfinishedJobs").asLong(-1) != 0) {
      throw new IllegalStateException("Model comparison stopped: unknown usage/cost or unfinished work");
    }
    JsonNode cost = totals.path("estimatedChf");
    if ((!cost.isNumber() && totals.path("calls").asLong(-1) != 0)
        || (cost.isNumber() && (cost.decimalValue().signum() < 0
            || cost.decimalValue().compareTo(maxCost) >= 0))) {
      throw new IllegalStateException("Model comparison estimated-cost ceiling reached or unknown");
    }
  }

  static JsonNode streamResult(String events) {
    JsonNode result = null;
    try {
      for (String event : events.replace("\r\n", "\n").split("\n\n")) {
        String type = null;
        StringBuilder data = new StringBuilder();
        for (String line : event.split("\n")) {
          if (line.startsWith("event:")) type = line.substring(6).strip();
          if (line.startsWith("data:")) data.append(line.substring(5).strip()).append('\n');
        }
        if ("error".equals(type)) throw new IllegalStateException("Profiled answer stream reported an error");
        if ("result".equals(type)) {
          if (result != null) throw new IllegalStateException("Multiple stream results");
          result = JSON.readTree(data.toString());
        }
      }
    } catch (IOException exception) {
      throw new IllegalStateException("Could not parse the answer stream result", exception);
    }
    if (result == null) throw new IllegalStateException("Profiled stream has no final answer");
    return result;
  }

  static void requireBoundedFixture(String fixture) {
    if (fixture == null || fixture.isBlank() || fixture.length() > 2000) {
      throw new IllegalArgumentException("Paired evaluation requires a bounded synthetic fixture");
    }
  }

  static boolean isAbstention(String text) {
    String normalized = text.toLowerCase(java.util.Locale.ROOT);
    return List.of("not provide", "not enough", "insufficient", "not documented",
        "no founder", "no single", "not confirmed", "neither", "cannot", "can't",
        "conflicting", "not approved").stream().anyMatch(normalized::contains);
  }

  static void requireExecution(JsonNode answer, String model, String planner, Boolean cacheHit) {
    JsonNode execution = answer.path("executionMetadata");
    if (!model.equals(execution.path("answerModelId").asText())
        || execution.path("groundingModelId").asText().isBlank()
        || (planner != null && !planner.equals(execution.path("plannerModelId").asText()))
        || (planner == null && !execution.path("plannerModelId").isNull())
        || !execution.path("answerCacheHit").isBoolean()
        || (cacheHit != null && execution.path("answerCacheHit").asBoolean() != cacheHit)) {
      throw new AssertionError("Paired answer execution metadata does not match its actual invocation");
    }
  }

  private static boolean hasSource(JsonNode response, String filename) {
    for (JsonNode source : response.path("sources")) {
      if (source.path("source").asText().endsWith(filename)) return true;
    }
    return false;
  }
}
