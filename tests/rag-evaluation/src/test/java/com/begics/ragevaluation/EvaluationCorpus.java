package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Loads evaluation corpora and builds synthetic fixture files. */
final class EvaluationCorpus {
  private static final ObjectMapper JSON = new ObjectMapper();

  private EvaluationCorpus() {}

  static List<RagEvaluationSession.Upload> loadCorpus(Path directory) throws IOException {
    Path root = directory.toRealPath();
    JsonNode manifest = JSON.readTree(root.resolve("manifest.json").toFile());
    JsonNode files = manifest.path("files");
    assertTrue(files.isArray() && files.size() > 0 && files.size() <= 12,
        "Corpus manifest must include 1 to 12 files.");
    List<RagEvaluationSession.Upload> uploads = new ArrayList<>();
    Set<String> unique = new HashSet<>();
    for (JsonNode item : files) {
      String filename = item.asText();
      assertTrue(filename.matches("[A-Za-z0-9][A-Za-z0-9._-]*"), "Corpus filenames must be simple basenames.");
      assertTrue(unique.add(filename), "Corpus contains a duplicate filename.");
      Path file = root.resolve(filename).toRealPath();
      assertTrue(file.startsWith(root) && Files.isRegularFile(file),
          "Corpus files must stay within the corpus directory and be regular files.");
      byte[] content = Files.readAllBytes(file);
      assertTrue(content.length > 0 && content.length <= 20 * 1024 * 1024, "Corpus file size is outside bounds.");
      uploads.add(new RagEvaluationSession.Upload(filename, contentType(filename), content));
    }
    return uploads;
  }

  static List<JsonNode> readQuestionFile(Path path, Set<String> sources) throws IOException {
    JsonNode questions = JSON.readTree(path.toFile());
    assertTrue(questions.isArray() && questions.size() == sources.size(),
        "Each corpus file must have exactly one evaluation question.");
    Set<String> referenced = new HashSet<>();
    List<JsonNode> result = new ArrayList<>();
    for (JsonNode item : questions) {
      assertTrue(item.path("user_input").isTextual() && !item.path("user_input").asText().isBlank());
      assertTrue(item.path("reference").isTextual() && !item.path("reference").asText().isBlank());
      String source = item.path("source").asText();
      assertTrue(sources.contains(source) && referenced.add(source),
          "Question source must map to exactly one manifested corpus file.");
      result.add(item);
    }
    return result;
  }

  /** Fixture paths are relative to the repository root; Maven runs the tests from the module directory. */
  static Path repositoryPath(String relative) {
    return RagEvaluationSession.findRepositoryRoot(Path.of(System.getProperty("user.dir"))).resolve(relative);
  }

  /** A minimal valid PDF with one line of Helvetica text. */
  static byte[] singlePagePdf(String text) {
    String stream = "BT /F1 14 Tf 72 720 Td (" + text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
        + ") Tj ET";
    List<String> objects = List.of(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
            + "/Resources << /Font << /F1 5 0 R >> >> >>",
        "<< /Length " + stream.length() + " >>\nstream\n" + stream + "\nendstream",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
    StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
    List<Integer> offsets = new ArrayList<>();
    for (int i = 0; i < objects.size(); i++) {
      offsets.add(pdf.length());
      pdf.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
    }
    int xref = pdf.length();
    pdf.append("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
    for (int offset : offsets) {
      pdf.append(String.format("%010d 00000 n \n", offset));
    }
    pdf.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R >>\nstartxref\n")
        .append(xref).append("\n%%EOF\n");
    return pdf.toString().getBytes(StandardCharsets.US_ASCII);
  }

  private static String contentType(String filename) {
    return switch (filename.substring(filename.lastIndexOf('.') + 1).toLowerCase()) {
      case "md" -> "text/markdown";
      case "csv" -> "text/csv";
      case "pdf" -> "application/pdf";
      case "png" -> "image/png";
      default -> throw new IllegalArgumentException("Unsupported evaluation corpus file: " + filename);
    };
  }
}
