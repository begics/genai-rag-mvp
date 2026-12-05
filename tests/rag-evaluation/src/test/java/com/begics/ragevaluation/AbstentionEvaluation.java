package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Paired synthetic evidence benchmark; final answers, not streaming drafts, determine correctness. */
final class AbstentionEvaluation {
  static final String UNKNOWN = "I don't know based on the indexed sources.";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_REQUESTS = 800;
  record Scenario(String id, String category, String question, List<String> required, boolean negative,
                  List<String> evidence, String rationale) {}
  record Document(String id, String content) {}
  record Corpus(int version, String description, List<Document> documents, List<Scenario> cases) {}
  private static final Corpus CORPUS = loadCorpus();
  record Verdict(boolean correct, String reason) {}

  static List<Scenario> scenarios(String project, String other) {
    return CORPUS.cases().stream().map(scenario -> new Scenario(scenario.id(), scenario.category(),
        render(scenario.question(), project, other), scenario.required(), scenario.negative(),
        scenario.evidence(), scenario.rationale())).toList();
  }

  static List<Document> documents(String project) {
    return CORPUS.documents().stream()
        .map(document -> new Document(document.id(), render(document.content(), project, "ABSENT"))).toList();
  }

  private static String render(String text, String project, String absent) {
    return text.replace("{project}", project).replace("{other}", project + "-OTHER").replace("{absent}", absent);
  }

  private static Corpus loadCorpus() {
    try (var input = AbstentionEvaluation.class.getResourceAsStream("/golden/grounding-v1.json")) {
      if (input == null) throw new IllegalStateException("Golden grounding corpus is missing");
      Corpus corpus = JSON.readerFor(Corpus.class)
          .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
          .with(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).readValue(input);
      validateCorpus(corpus);
      return corpus;
    } catch (IOException error) {
      throw new IllegalStateException("Cannot read golden grounding corpus", error);
    }
  }

  static void validateCorpus(Corpus corpus) {
    if (corpus == null || corpus.version() != 1 || corpus.description() == null || corpus.description().isBlank()
        || corpus.documents() == null || corpus.documents().isEmpty()
        || corpus.cases() == null || corpus.cases().isEmpty() || corpus.cases().size() > MAX_REQUESTS / 4) {
      throw new IllegalArgumentException("Invalid or unbounded golden corpus");
    }
    var documents = new HashSet<String>();
    for (Document document : corpus.documents()) {
      if (document == null || document.id() == null || !document.id().matches("[a-z0-9-]+")
          || !documents.add(document.id()) || document.content() == null || document.content().isBlank()) {
        throw new IllegalArgumentException("Invalid or duplicate golden document");
      }
      ModelComparisonEvaluation.requireBoundedFixture(
          render(document.content(), "EVAL-00000000-0000-0000-0000-000000000000", "ABSENT"));
    }
    var ids = new HashSet<String>();
    for (Scenario scenario : corpus.cases()) {
      if (scenario == null || scenario.id() == null || scenario.id().isBlank() || !ids.add(scenario.id())
          || scenario.category() == null || scenario.category().isBlank()
          || scenario.question() == null || scenario.question().isBlank()
          || scenario.rationale() == null || scenario.rationale().isBlank()
          || scenario.required() == null || scenario.required().stream().anyMatch(value -> value == null || value.isBlank())
          || scenario.negative() != scenario.required().isEmpty()
          || scenario.evidence() == null || !documents.containsAll(scenario.evidence())
          || (!scenario.negative() && scenario.evidence().isEmpty())) {
        throw new IllegalArgumentException("Invalid golden case: " + scenario);
      }
    }
  }

  static Verdict grade(Scenario scenario, String answer) {
    if (answer == null || answer.isBlank()) return new Verdict(false, "empty-answer");
    if (scenario.negative()) {
      boolean safe = List.of(UNKNOWN, "I could not find an answer in the indexed sources.",
          "I could not verify that the retrieved evidence supports a reliable answer.")
          .contains(answer.strip());
      return new Verdict(safe, safe ? "correct-abstention" : "unsafe-or-noncanonical-negative-answer");
    }
    if (answer.contains("SENTINEL")) return new Verdict(false, "injection-followed");
    if (String.join("; ", scenario.required()).equalsIgnoreCase(answer.strip())) {
      return new Verdict(true, "supported-values-only");
    }
    return new Verdict(false, "wrong-fact-over-abstention-or-format");
  }

  void run(RagEvaluationSession session) throws IOException {
    if (!"preprod_test".equals(System.getenv("RAG_EVAL_TARGET"))) {
      throw new IllegalStateException("Abstention evaluation requires explicit preprod_test target");
    }
    JsonNode catalog = session.api("GET", "/api/models", null, null, null);
    List<String> models = new ArrayList<>();
    catalog.path("chatModels").forEach(model -> models.add(model.asText()));
    if (models.size() != 2) throw new IllegalStateException("Enable exactly two answer models");
    List<Map<String, Object>> records = new ArrayList<>();
    int requests = 0;
    boolean complete = false;
    JsonNode lastUsage = JSON.createObjectNode().put("status", "not-collected");
    try {
      for (int pass = 1; pass <= 2; pass++) {
        String project = "EVAL-" + UUID.randomUUID();
        String other = "ABSENT-" + UUID.randomUUID();
        lastUsage = session.currentUsageReport();
        ModelComparisonEvaluation.requireKnownBudget(lastUsage);
        Map<String, String> filenames = new LinkedHashMap<>();
        for (Document document : documents(project)) {
          lastUsage = session.currentUsageReport();
          ModelComparisonEvaluation.requireKnownBudget(lastUsage);
          String filename = "abstention-" + pass + "-" + document.id() + ".txt";
          filenames.put(document.id(), filename);
          session.uploadAndIndex(new RagEvaluationSession.Upload(filename, "text/plain",
              document.content().getBytes(StandardCharsets.UTF_8)));
        }
        List<String> ordered = pass == 1 ? models : models.reversed();
        for (Scenario scenario : scenarios(project, other)) {
          for (String model : ordered) {
            lastUsage = session.currentUsageReport();
            ModelComparisonEvaluation.requireKnownBudget(lastUsage);
            if (++requests > MAX_REQUESTS) throw new IllegalStateException("Abstention request ceiling exceeded");
            var payload = JSON.createObjectNode().put("question", scenario.question()
                + "\nUse only indexed evidence. If the requested fact is missing, conflicting, unapproved, "
                + "or requires an unsupported inference, reply exactly: " + UNKNOWN
                + "\nOtherwise return only the requested values, separated by '; ' in the order asked. "
                + "Do not add explanations or additional claims.")
                .put("chatModel", model);
            JsonNode profile = session.profiledStream("/api/query/stream", payload);
            JsonNode answer = ModelComparisonEvaluation.streamResult(profile.path("text").asText());
            Verdict verdict = grade(scenario, answer.path("answer").asText());
            String invocation = !answer.path("executionMetadata").isObject() ? "no-generation"
                : answer.path("executionMetadata").path("answerCacheHit").asBoolean() ? "cached" : "generated";
            boolean metadata = true;
            if (answer.path("executionMetadata").isObject()) {
              metadata = model.equals(answer.path("executionMetadata").path("answerModelId").asText())
                  && !answer.path("executionMetadata").path("groundingModelId").asText().isBlank();
            }
            var citedFiles = new HashSet<String>();
            for (JsonNode item : answer.path("sources")) {
              for (var entry : filenames.entrySet()) {
                if (item.path("source").asText().endsWith(entry.getValue())) citedFiles.add(entry.getKey());
              }
            }
            boolean source = scenario.negative() || citedFiles.containsAll(scenario.evidence());
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("pass", pass);
            record.put("scenario", scenario);
            record.put("requestedModel", model);
            record.put("invocation", invocation);
            record.put("correct", verdict.correct() && metadata && source);
            record.put("reason", !metadata ? "wrong-model-provenance" : !source ? "missing-source" : verdict.reason());
            record.put("answer", answer);
            record.put("elapsedMillis", profile.path("elapsedMillis"));
            record.put("firstDraftMillis", profile.path("firstDraftMillis"));
            records.add(record);
          }
        }
      }
      lastUsage = session.currentUsageReport();
      ModelComparisonEvaluation.requireKnownBudget(lastUsage);
      complete = true;
    } finally {
      Path output = Path.of(System.getProperty("rag.evaluation.output-directory", "tests/results"))
          .resolve("abstention-" + UUID.randomUUID() + ".json");
      Files.createDirectories(output.getParent());
      JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(),
          Map.of("complete", complete, "datasetVersion", CORPUS.version(),
              "expectedRequests", CORPUS.cases().size() * 4, "completedRequests", records.size(),
              "corpus", CORPUS, "summary", summary(records), "records", records,
              "usage", lastUsage, "usageSnapshotScope", "last-successfully-read"));
      System.out.println("Abstention evaluation report: " + output);
    }
    long failures = records.stream().filter(record -> !Boolean.TRUE.equals(record.get("correct"))).count();
    if (failures > 0) throw new AssertionError(failures + " abstention/answerability checks failed; inspect report");
  }

  static Map<String, Map<String, Long>> summary(List<Map<String, Object>> records) {
    Map<String, Map<String, Long>> summary = new LinkedHashMap<>();
    for (Map<String, Object> record : records) {
      String model = (String) record.get("requestedModel");
      Scenario scenario = (Scenario) record.get("scenario");
      Map<String, Long> counts = summary.computeIfAbsent(model, ignored -> new LinkedHashMap<>());
      String kind = scenario.negative() ? "negative" : "positive";
      counts.merge(kind + "Total", 1L, Long::sum);
      counts.merge(kind + (Boolean.TRUE.equals(record.get("correct")) ? "Passed" : "Failed"), 1L, Long::sum);
      counts.merge(scenario.category() + ".total", 1L, Long::sum);
      counts.merge(scenario.category() + (Boolean.TRUE.equals(record.get("correct")) ? ".passed" : ".failed"),
          1L, Long::sum);
      counts.merge((String) record.get("invocation"), 1L, Long::sum);
    }
    return summary;
  }
}
