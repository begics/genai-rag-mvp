package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Scraped public-source cases that a named reviewer approved with promote_golden_candidates.py. */
final class ReviewedSourceCorpus {
  /** Scraped pages are longer than the synthetic fixtures; the largest collected page is about 7,500 characters. */
  static final int MAX_FIXTURE_CHARS = 8000;

  private ReviewedSourceCorpus() {}

  static AbstentionEvaluation.Corpus load(String file) throws IOException {
    if (file == null || file.isBlank()) {
      throw new IllegalStateException("Set RAG_REVIEWED_GOLDEN_FILE to a promoted, reviewed corpus file");
    }
    return corpus(new ObjectMapper().readTree(Files.readAllBytes(Path.of(file))));
  }

  static AbstentionEvaluation.Corpus corpus(JsonNode data) throws IOException {
    if (data.path("schemaVersion").asInt() != 1 || !"APPROVED".equals(data.path("reviewStatus").asText())
        || data.path("reviewer").asText().isBlank() || data.path("reviewedAt").asText().isBlank()) {
      throw new IllegalArgumentException("Corpus is not a reviewed, approved promotion");
    }
    var mapper = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES);
    var corpus = mapper.treeToValue(data.path("corpus"), AbstentionEvaluation.Corpus.class);
    AbstentionEvaluation.validateCorpus(corpus, MAX_FIXTURE_CHARS);
    Map<String, String> hashes = new HashMap<>();
    for (var source : data.path("sources")) {
      if (hashes.put(source.path("fixture").asText(), source.path("fixtureSha256").asText()) != null) {
        throw new IllegalArgumentException("Duplicate reviewed source");
      }
    }
    for (var document : corpus.documents()) {
      if (!sha256(document.content()).equals(hashes.get(document.id()))) {
        throw new IllegalArgumentException("Reviewed document does not match its recorded source hash");
      }
    }
    long negatives = corpus.cases().stream().filter(AbstentionEvaluation.Scenario::negative).count();
    if (negatives == 0 || negatives == corpus.cases().size()) {
      throw new IllegalArgumentException("Reviewed corpus needs both answerable and unanswerable cases");
    }
    return corpus;
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of().formatHex(
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 unavailable", failure);
    }
  }
}
