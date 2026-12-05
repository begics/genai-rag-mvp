package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class HsluCasGoldenCorpus {
  private HsluCasGoldenCorpus() {}

  static JsonNode load() throws IOException {
    try (var input = HsluCasGoldenCorpus.class.getResourceAsStream("/golden/hslu-cas-grounding-v1.json")) {
      if (input == null) throw new IOException("HSLU CAS golden corpus is missing");
      return new ObjectMapper().readTree(input);
    }
  }

  static AbstentionEvaluation.Corpus liveSmokeCorpus(JsonNode data) throws IOException {
    var full = corpus(data);
    var document = full.documents().getFirst();
    var cases = full.cases().stream()
        .filter(scenario -> scenario.evidence().equals(List.of(document.id()))).toList();
    var smoke = new AbstentionEvaluation.Corpus(full.version(),
        "HSLU live smoke subset: one verified teaching note, two positives and two strict abstentions.",
        List.of(document), cases);
    AbstentionEvaluation.validateCorpus(smoke);
    return smoke;
  }

  static AbstentionEvaluation.Corpus corpus(JsonNode data) throws IOException {
    var mapper = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES);
    var corpus = mapper.treeToValue(data.path("corpus"), AbstentionEvaluation.Corpus.class);
    AbstentionEvaluation.validateCorpus(corpus);
    if (data.path("version").asInt() != 1 || data.path("negativePassThreshold").asDouble() != 1.0
        || corpus.cases().size() != 100 || corpus.documents().size() != 25
        || corpus.cases().stream().filter(AbstentionEvaluation.Scenario::negative).count() != 50) {
      throw new IllegalArgumentException("Invalid HSLU case counts or refusal threshold");
    }
    Map<String, JsonNode> inventory = new HashMap<>();
    for (var item : data.path("inventory")) {
      String path = item.path("path").asText();
      if (!path.endsWith(".pdf") || path.contains("/") || path.contains("\\")
          || !item.path("sha256").asText().matches("[a-f0-9]{64}")
          || item.path("pages").asInt() < 1 || item.path("bytes").asLong() < 1
          || item.path("textPages").asInt() < 0 || item.path("textPages").asInt() > item.path("pages").asInt()
          || inventory.put(path, item) != null) {
        throw new IllegalArgumentException("Invalid HSLU PDF inventory");
      }
    }
    Map<String, JsonNode> provenance = new HashMap<>();
    var pages = new HashSet<String>();
    for (var item : data.path("provenance")) {
      var pdf = inventory.get(item.path("path").asText());
      int page = item.path("physicalPage").asInt();
      if (pdf == null || page < 1 || page > pdf.path("pages").asInt()
          || item.path("pages").asInt() != pdf.path("pages").asInt()
          || !item.path("sha256").asText().equals(pdf.path("sha256").asText())
          || !item.path("extractedPageSha256").asText().matches("[a-f0-9]{64}")
          || !"CURATED_PARAPHRASE".equals(item.path("evidenceScope").asText())
          || !item.path("markers").isArray() || item.path("markers").isEmpty()
          || !pages.add(pdf.path("sha256").asText() + ":" + page)
          || provenance.put(item.path("fixture").asText(), item) != null) {
        throw new IllegalArgumentException("Invalid HSLU evidence provenance");
      }
    }
    if (provenance.size() != corpus.documents().size()) {
      throw new IllegalArgumentException("Missing HSLU evidence provenance");
    }
    Map<String, String> notes = new HashMap<>();
    for (var document : corpus.documents()) {
      var item = provenance.get(document.id());
      if (item == null || !document.content().contains("Original PDF: " + item.path("path").asText() + ".")
          || !document.content().contains("Physical PDF page (1-based): " + item.path("physicalPage").asInt() + ".")
          || !document.content().contains("curated teaching-fact paraphrase")) {
        throw new IllegalArgumentException("HSLU note does not match its provenance");
      }
      notes.put(document.id(), document.content());
    }
    var questions = new HashSet<String>();
    for (var scenario : corpus.cases()) {
      if (!questions.add(scenario.question()) || scenario.evidence().size() != 1
          || !scenario.question().startsWith("Using only the teaching note")
          || (!scenario.negative() && (scenario.required().size() != 1
              || !notes.get(scenario.evidence().getFirst()).toLowerCase(Locale.ROOT)
                  .contains(scenario.required().getFirst().toLowerCase(Locale.ROOT))))) {
        throw new IllegalArgumentException("Invalid HSLU golden answer or evidence scope");
      }
    }
    for (var document : corpus.documents()) {
      List<AbstentionEvaluation.Scenario> cases = corpus.cases().stream()
          .filter(scenario -> scenario.evidence().contains(document.id())).toList();
      if (cases.size() != 4 || cases.stream().filter(AbstentionEvaluation.Scenario::negative).count() != 2) {
        throw new IllegalArgumentException("Each HSLU note needs two positive and two negative controls");
      }
    }
    return corpus;
  }
}
