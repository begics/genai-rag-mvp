package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

final class DojPdfGoldenCorpus {
  private DojPdfGoldenCorpus() {}

  static JsonNode load() throws IOException {
    try (var input = DojPdfGoldenCorpus.class.getResourceAsStream("/golden/doj-pdf-grounding-v1.json")) {
      if (input == null) throw new IOException("PDF-derived golden corpus is missing");
      return new ObjectMapper().readTree(input);
    }
  }

  static AbstentionEvaluation.Corpus corpus(JsonNode data) throws IOException {
    var mapper = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES);
    var corpus = mapper.treeToValue(data.path("corpus"), AbstentionEvaluation.Corpus.class);
    AbstentionEvaluation.validateCorpus(corpus);
    if (data.path("version").asInt() != 1 || data.path("negativePassThreshold").asDouble() != 1.0
        || corpus.cases().size() != 200 || corpus.documents().size() != 80
        || corpus.cases().stream().filter(AbstentionEvaluation.Scenario::negative).count() != 120) {
      throw new IllegalArgumentException("Invalid PDF golden case counts or refusal threshold");
    }
    Map<String, JsonNode> provenance = new HashMap<>();
    var pages = new HashSet<String>();
    for (JsonNode item : data.path("provenance")) {
      String path = item.path("path").asText();
      int page = item.path("physicalPage").asInt();
      if (!path.matches("data-set-(1|2|6|7|8|9)/EFTA[0-9]{8}\\.pdf")
          || !item.path("sha256").asText().matches("[a-f0-9]{64}")
          || page < 1 || page > item.path("pages").asInt()
          || !item.path("identifier").asText().matches("EFTA[0-9]{8}")
          || !"IDENTIFIER_ONLY".equals(item.path("evidenceScope").asText())
          || !pages.add(path + ":" + page)
          || provenance.put(item.path("fixture").asText(), item) != null) {
        throw new IllegalArgumentException("Invalid or duplicate PDF page provenance");
      }
    }
    if (provenance.size() != corpus.documents().size()) {
      throw new IllegalArgumentException("Missing PDF page provenance");
    }
    for (var document : corpus.documents()) {
      var item = provenance.get(document.id());
      if (item == null || !document.content().contains(item.path("identifier").asText())
          || !document.content().contains("Physical PDF page (1-based): " + item.path("physicalPage").asInt() + ".")) {
        throw new IllegalArgumentException("PDF excerpt does not match page provenance");
      }
    }
    for (var scenario : corpus.cases()) {
      if (scenario.evidence().size() != 1
          || (!scenario.negative() && !scenario.required().equals(
              java.util.List.of(provenance.get(scenario.evidence().getFirst()).path("identifier").asText())))) {
        throw new IllegalArgumentException("PDF golden answer does not match its evidence");
      }
    }
    return corpus;
  }
}
