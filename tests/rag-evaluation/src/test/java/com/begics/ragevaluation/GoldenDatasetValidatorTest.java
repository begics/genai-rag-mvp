package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Validates grounding corpus JSON files against the shared schema and integrity rules.
 *
 * <p>Checks performed:</p>
 * <ul>
 *   <li>Every JSON file parses as valid JSON.</li>
 *   <li>Required top-level fields present: version, description, documents, cases.</li>
 *   <li>Case IDs are unique within each file.</li>
 *   <li>Document IDs referenced by case evidence exist in the documents array.</li>
 *   <li>Every case has non-empty question, rationale, and evidence (when negative=true, evidence may be empty for absent-entity cases).</li>
 *   <li>Negative cases have empty {@code required} array; positive cases have non-empty {@code required}.</li>
 *   <li>Schema version field is present and is an integer.</li>
 * </ul>
 */
class GoldenDatasetValidatorTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Set<String> REQUIRED_TOP_LEVEL =
      Set.of("version", "description", "documents", "cases");

  private static final Set<String> REQUIRED_CASE_FIELDS =
      Set.of("id", "category", "question", "required", "negative", "evidence", "rationale");

  @Test
  void allGoldenDatasetsAreValid() throws Exception {
    Path goldenDir = Path.of("src/test/resources/golden");
    assertTrue(Files.isDirectory(goldenDir), "Golden directory must exist: " + goldenDir);

    Path[] files = Files.list(goldenDir)
        .filter(p -> p.getFileName().toString().endsWith("grounding-v1.json"))
        .sorted()
        .toArray(Path[]::new);
    assertFalse(files.length == 0, "At least one golden dataset must exist");

    for (Path file : files) {
      validateDataset(file, file.getFileName().toString());
    }
  }

  private void validateDataset(Path file, String fileName) throws Exception {
    JsonNode root;
    try (var input = Files.newInputStream(file)) {
      root = MAPPER.readTree(input);
    } catch (Exception e) {
      fail(fileName + ": invalid JSON: " + e.getMessage());
      return;
    }

    JsonNode dataset = root.has("corpus") ? root.get("corpus") : root;

    // Required fields are stored in corpus for provenance-wrapped datasets.
    for (String field : REQUIRED_TOP_LEVEL) {
      assertTrue(dataset.has(field), fileName + ": missing required corpus field '" + field + "'");
    }

    // version must be an integer
    JsonNode version = dataset.get("version");
    assertTrue(version != null && version.isInt(),
        fileName + ": 'version' must be an integer, got " + (version == null ? "missing" : version.getNodeType()));

    // documents array
    JsonNode documents = dataset.get("documents");
    assertTrue(documents != null && documents.isArray(),
        fileName + ": 'documents' must be an array");

    Set<String> docIds = new LinkedHashSet<>();
    if (documents != null && documents.isArray()) {
      for (JsonNode doc : documents) {
        assertTrue(doc.has("id"), fileName + ": document missing 'id'");
        assertTrue(doc.has("content"), fileName + ": document '" + doc.get("id").asText() + "' missing 'content'");
        String docId = doc.get("id").asText();
        assertTrue(docIds.add(docId), fileName + ": duplicate document id '" + docId + "'");
      }
      for (JsonNode doc : documents) {
        if (doc.has("replaces")) {
          String older = doc.get("replaces").asText();
          assertTrue(docIds.contains(older) && !older.equals(doc.get("id").asText()),
              fileName + ": '" + doc.get("id").asText() + "' replaces unknown document '" + older + "'");
        }
      }
    }

    // cases array
    JsonNode cases = dataset.get("cases");
    assertTrue(cases != null && cases.isArray(),
        fileName + ": 'cases' must be an array");
    assertTrue(cases.size() > 0, fileName + ": must contain at least one case");

    Set<String> caseIds = new HashSet<>();
    if (cases != null && cases.isArray()) {
      for (JsonNode caseNode : cases) {
        validateCase(fileName, caseNode, docIds, caseIds);
      }
    }

    // datasetVersion is optional but if present must be a string
    if (dataset.has("datasetVersion")) {
      assertTrue(dataset.get("datasetVersion").isTextual(),
          fileName + ": 'datasetVersion' must be a string");
    }
  }

  private void validateCase(String fileName, JsonNode caseNode, Set<String> docIds, Set<String> caseIds) {
    // Required case fields
    for (String field : REQUIRED_CASE_FIELDS) {
      assertTrue(caseNode.has(field),
          fileName + ": case missing required field '" + field + "' (id=" + safeId(caseNode) + ")");
    }

    // Case ID unique
    String caseId = caseNode.get("id").asText();
    assertNotNull(caseId, fileName + ": case 'id' must not be null");
    assertFalse(caseId.isBlank(), fileName + ": case 'id' must not be blank");
    assertTrue(caseIds.add(caseId), fileName + ": duplicate case id '" + caseId + "'");

    // category non-blank
    assertFalse(caseNode.get("category").asText().isBlank(),
        fileName + ": case '" + caseId + "' category must not be blank");

    // question non-blank
    assertFalse(caseNode.get("question").asText().isBlank(),
        fileName + ": case '" + caseId + "' question must not be blank");

    // rationale non-blank
    assertFalse(caseNode.get("rationale").asText().isBlank(),
        fileName + ": case '" + caseId + "' rationale must not be blank");

    // required is an array
    JsonNode required = caseNode.get("required");
    assertTrue(required.isArray(),
        fileName + ": case '" + caseId + "' 'required' must be an array");

    // negative is boolean
    JsonNode negative = caseNode.get("negative");
    assertTrue(negative.isBoolean(),
        fileName + ": case '" + caseId + "' 'negative' must be a boolean");

    // evidence is array of strings
    JsonNode evidence = caseNode.get("evidence");
    assertTrue(evidence.isArray(),
        fileName + ": case '" + caseId + "' 'evidence' must be an array");
    Set<String> evidenceIds = new HashSet<>();
    for (JsonNode ev : evidence) {
      assertTrue(ev.isTextual(),
          fileName + ": case '" + caseId + "' evidence entry must be a string");
      String evId = ev.asText();
      assertTrue(docIds.contains(evId),
          fileName + ": case '" + caseId + "' evidence references unknown document '" + evId + "'");
      assertTrue(evidenceIds.add(evId),
          fileName + ": case '" + caseId + "' has duplicate evidence document '" + evId + "'");
    }

    // Consistency: negative cases must have empty required; positive cases must have non-empty required
    boolean isNegative = negative.asBoolean();
    int requiredCount = required.size();
    if (isNegative) {
      assertEquals(0, requiredCount,
          fileName + ": negative case '" + caseId + "' must have empty 'required' array");
    } else {
      assertTrue(requiredCount > 0,
          fileName + ": positive case '" + caseId + "' must have non-empty 'required' array");
    }
  }

  private static String safeId(JsonNode node) {
    JsonNode id = node.get("id");
    return id == null || !id.isTextual() ? "<missing>" : id.asText();
  }
}
