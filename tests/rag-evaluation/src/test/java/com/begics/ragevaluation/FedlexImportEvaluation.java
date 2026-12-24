package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Paid end-to-end check of the Fedlex importer through the running application: imports the revised Data Protection
 * Act (SR 235.1) from the real Fedlex into the evaluation workspace, lets it pass the ordinary screening and indexing,
 * and asks about its Art. 1. The connector's live tests prove the fetch; this proves the imported text is searchable
 * and cited. Fedlex is free; the screening, embeddings and the answer are provider calls.
 */
final class FedlexImportEvaluation {
  static final String SR_NUMBER = "235.1";
  static final String QUESTION = "Welchen Zweck verfolgt das Datenschutzgesetz gemäss Artikel 1?";
  /** Art. 1 DSG: "Dieses Gesetz bezweckt den Schutz der Persönlichkeit und der Grundrechte ..." */
  static final List<String> REQUIRED = List.of("persönlichkeit", "grundrechte");

  private FedlexImportEvaluation() {}

  static void run(RagEvaluationSession session) {
    JsonNode upload = session.importCatalogText("FEDLEX", SR_NUMBER);
    String key = upload.path("key").asText();
    String filename = upload.path("filename").asText();
    assertFalse(key.isBlank(), "The Fedlex import returned no object key: " + upload);
    session.trackUploadedKey(key);
    System.out.println("FEDLEX imported SR " + SR_NUMBER + " as " + filename + " (" + upload.path("sizeBytes").asLong()
        + " bytes)");
    session.indexUploadedKey(key, filename);

    JsonNode response = session.query(QUESTION);
    String answer = response.path("answer").asText();
    List<String> sources = new ArrayList<>();
    response.path("sources").forEach(source -> sources.add(source.path("source").asText()));
    System.out.println("FEDLEX answer: " + answer);
    System.out.println("FEDLEX sources: " + sources);
    String lower = answer.toLowerCase(Locale.ROOT);
    for (String required : REQUIRED) {
      assertTrue(lower.contains(required), "The answer must state the purpose of Art. 1 DSG (" + required + "): " + answer);
    }
    // Sources carry the display name of the file, not its storage key.
    assertTrue(sources.contains(filename), "The answer must cite the imported Fedlex act " + filename + ", cited: "
        + sources);
    // The title is spelt out in ASCII, not cut: "über" once became "ber".
    assertTrue(filename.contains("ueber den Datenschutz"), "Unexpected file name for SR 235.1: " + filename);
  }
}
