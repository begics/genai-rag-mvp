package com.begics.rag.quality;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class EvaluationDatasetCatalog {
  public enum Mode { RAGAS, GOLDEN, ALL }

  private final Path root;
  private final ObjectMapper json;

  public EvaluationDatasetCatalog(
      @Value("${app.evaluation.data-dir:tests}") Path root, ObjectMapper json) {
    this.root = root;
    this.json = json;
  }

  public List<DatasetSummary> list() {
    List<DatasetSummary> result = new ArrayList<>();
    for (Definition definition : definitions().values()) {
      result.add(new DatasetSummary(definition.id(), definition.description(), definition.mode(),
          definition.documents().size(), questionCount(definition),
          available(definition)));
    }
    return List.copyOf(result);
  }

  public LoadedDataset load(String id) {
    Definition definition = definitions().get(id);
    if (definition == null) {
      throw new IllegalArgumentException("Unknown evaluation dataset");
    }
    if (!available(definition)) {
      throw new IllegalStateException("Evaluation dataset files are unavailable: " + id);
    }
    try {
      List<Question> questions = definition.preparedPath() != null
          ? List.of()
          : definition.questionsPath() == null
          ? goldenQuestions(definition.goldenPath())
          : ragasQuestions(definition.questionsPath());
      List<JsonNode> preparedRecords = definition.preparedPath() == null
          ? List.of()
          : preparedRecords(definition.preparedPath());
      if ("hslu-rag".equals(definition.id())) {
        questions = new ArrayList<>(questions);
        questions.addAll(ragasQuestions(
            "evaluation-documents/rag-error-cases/ragas-questions.json"));
      }
      List<Document> documents = new ArrayList<>();
      for (String relative : definition.documents()) {
        Path path = root.resolve(relative);
        documents.add(new Document(path.getFileName().toString(), Files.readAllBytes(path),
            Files.probeContentType(path)));
      }
      if (definition.goldenPath() != null && definition.documents().isEmpty()) {
        JsonNode data = read(definition.goldenPath());
        JsonNode corpus = data.path("corpus");
        JsonNode sourceDocuments = corpus.isObject()
            ? corpus.path("documents")
            : data.path("documents");
        for (JsonNode document : sourceDocuments) {
          documents.add(new Document(document.path("id").asText() + ".txt",
              document.path("content").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8),
              "text/plain"));
        }
      }
      return new LoadedDataset(definition.id(), definition.mode(), documents, questions,
          preparedRecords, fingerprint(definition.id(), definition.mode(), documents, questions, preparedRecords));
    } catch (IOException exception) {
      throw new IllegalStateException("Could not load evaluation dataset " + id, exception);
    }
  }

  String fingerprint(String id, Mode mode, List<Document> documents, List<Question> questions,
      List<JsonNode> records) {
    var manifest = documents.stream().map(doc ->
        List.of(doc.filename(), sha256(doc.content()))).toList();
    return sha256(json.writeValueAsBytes(List.of("evaluation-v2", id, mode, manifest, questions, records)));
  }

  static String runFingerprint(List<LoadedDataset> datasets) {
    if (datasets.isEmpty()) throw new IllegalStateException("No evaluation datasets available");
    if (datasets.size() == 1) return datasets.getFirst().sha256();
    String manifest = datasets.stream().map(dataset -> dataset.id() + ":" + dataset.sha256())
        .sorted().collect(java.util.stream.Collectors.joining("\n"));
    return sha256(manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private List<Question> ragasQuestions(String path) throws IOException {
    List<Question> questions = new ArrayList<>();
    for (JsonNode item : read(path)) {
      questions.add(new Question(
          id(item, questions.size()), item.path("user_input").asText(), item.path("reference").asText(),
          item.path("source").asText(null), false, List.of()));
    }
    return questions;
  }

  private List<Question> goldenQuestions(String path) throws IOException {
    JsonNode data = read(path);
    JsonNode corpus = data.path("corpus");
    List<Question> questions = new ArrayList<>();
    JsonNode cases = corpus.isObject() ? corpus.path("cases") : data.path("cases");
    for (JsonNode item : cases) {
      List<String> required = new ArrayList<>();
      item.path("required").forEach(value -> required.add(value.asText()));
      questions.add(new Question(
          item.path("id").asText(), item.path("question").asText(), item.path("rationale").asText(),
          null, item.path("negative").asBoolean(), List.copyOf(required)));
    }
    return questions;
  }

  private List<JsonNode> preparedRecords(String path) throws IOException {
    List<JsonNode> records = new ArrayList<>();
    read(path).forEach(records::add);
    return List.copyOf(records);
  }

  private int questionCount(Definition definition) {
    if ("all".equals(definition.id())) {
      return definitions().values().stream()
          .filter(item -> !"all".equals(item.id()) && available(item))
          .mapToInt(this::questionCount)
          .map(count -> Math.max(count, 0))
          .sum();
    }
    try {
      if (definition.preparedPath() != null) {
        return preparedRecords(definition.preparedPath()).size();
      }
      return (definition.goldenPath() != null && definition.questionsPath() == null)
          ? goldenQuestions(definition.goldenPath()).size()
          : ragasQuestions(definition.questionsPath()).size();
    } catch (IOException | RuntimeException ignored) {
      return -1;
    }
  }

  private boolean available(Definition definition) {
    if ("all".equals(definition.id())) {
      return definitions().values().stream()
          .filter(item -> !"all".equals(item.id()))
          .anyMatch(this::available);
    }
    return definition.documents().stream().allMatch(path -> Files.isRegularFile(root.resolve(path)))
        && (definition.questionsPath() == null
          || Files.isRegularFile(root.resolve(definition.questionsPath())))
        && (definition.goldenPath() == null
          || Files.isRegularFile(root.resolve(definition.goldenPath())))
        && (definition.preparedPath() == null
          || Files.isRegularFile(root.resolve(definition.preparedPath())))
        && (definition.documents().size() > 0 || definition.goldenPath() != null
          || definition.preparedPath() != null);
  }

  private JsonNode read(String relative) throws IOException {
    try (var input = Files.newInputStream(root.resolve(relative))) {
      return json.readTree(input);
    }
  }

  private static String id(JsonNode item, int index) {
    String value = item.path("id").asText(null);
    return value == null || value.isBlank() ? "case-" + (index + 1) : value;
  }

  private static Map<String, Definition> definitions() {
    Map<String, Definition> definitions = new LinkedHashMap<>();
    definitions.put("hslu-rag", new Definition(
        "hslu-rag", "HSLU RAG and error-case questions", Mode.RAGAS,
        List.of(
            "evaluation-documents/hslu/rag-course-architecture.md",
            "evaluation-documents/hslu/m2-rag-study-guide-eval.md",
            "evaluation-documents/hslu/agentdojo_results.csv",
            "evaluation-documents/hslu/guardrails-limits-and-trade-offs.pdf",
            "evaluation-documents/hslu/rag-course-architecture.png",
            "evaluation-documents/rag-error-cases/conflicting-approved-records.md",
            "evaluation-documents/rag-error-cases/superseded-policy-versions.md",
            "evaluation-documents/rag-error-cases/missing-response-deadline.md",
            "evaluation-documents/rag-error-cases/ambiguous-ocr-amount.md"),
        "evaluation-documents/hslu/ragas-questions.json", null, null));
    definitions.put("synthetic-planner", new Definition(
        "synthetic-planner", "Synthetic multi-part agent planner questions", Mode.RAGAS,
        List.of("evaluation-cases/synthetic-planner-seed.txt"),
        "evaluation-cases/synthetic-planner-ragas.json", null, null));
    definitions.put("synthetic-epstein", new Definition(
        "synthetic-epstein", "Fictional records and scheduling RAGAS questions", Mode.RAGAS,
        List.of("evaluation-documents/synthetic-epstein/fictional-records-review-order.pdf",
            "evaluation-documents/synthetic-epstein/fictional-scheduling-notice.pdf"),
        "evaluation-documents/synthetic-epstein/ragas-questions.json", null, null));
    definitions.put("synthetic-ragas", new Definition(
        "synthetic-ragas", "Ready synthetic RAGAS correctness and failure records", Mode.RAGAS,
        List.of(), null, null, "evaluation-cases/synthetic-ragas-records.json"));
    definitions.put("golden-grounding", new Definition(
        "golden-grounding", "200-case synthetic grounding and abstention corpus", Mode.GOLDEN,
        List.of(), null, "rag-evaluation/src/test/resources/golden/grounding-v1.json", null));
    definitions.put("golden-doj", new Definition(
        "golden-doj", "200-case PDF identifier grounding corpus", Mode.GOLDEN,
        List.of(), null, "rag-evaluation/src/test/resources/golden/doj-pdf-grounding-v1.json", null));
    definitions.put("golden-hslu-cas", new Definition(
        "golden-hslu-cas", "100-case HSLU CAS grounding corpus", Mode.GOLDEN,
        List.of(), null, "rag-evaluation/src/test/resources/golden/hslu-cas-grounding-v1.json", null));
    definitions.put("all", new Definition(
        "all", "All registered RAGAS and golden evaluation datasets", Mode.ALL,
        List.of(), null, null, null));
    return definitions;
  }

  public record Definition(String id, String description, Mode mode, List<String> documents,
                           String questionsPath, String goldenPath, String preparedPath) {}
  public record DatasetSummary(String id, String description, Mode mode, int documentCount,
                               int questionCount, boolean available) {}
  public record Document(String filename, byte[] content, String contentType) {}
  public record Question(String id, String question, String reference, String expectedSource,
                         boolean negative, List<String> required) {}
  public record LoadedDataset(String id, Mode mode, List<Document> documents,
                              List<Question> questions, List<JsonNode> preparedRecords, String sha256) {}
}
