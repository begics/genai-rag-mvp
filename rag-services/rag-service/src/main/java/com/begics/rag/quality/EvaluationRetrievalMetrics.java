package com.begics.rag.quality;

import com.begics.rag.contract.ApiModels;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

final class EvaluationRetrievalMetrics {
  private int cases;
  private int hits;
  private double reciprocalRanks;

  void observe(String expected, List<ApiModels.SourceReference> sources) {
    if (expected == null || expected.isBlank()) return;
    cases++;
    for (int i = 0; i < sources.size(); i++) {
      String actual = sources.get(i).source();
      if (actual != null && (actual.equals(expected) || actual.endsWith("/" + expected))) {
        hits++;
        reciprocalRanks += 1.0 / (i + 1);
        return;
      }
    }
  }

  JsonNode report(ObjectMapper json) {
    var result = json.createObjectNode().put("cases", cases).put("hits", hits);
    if (cases > 0) {
      result.put("hit_rate", (double) hits / cases);
      result.put("mrr", reciprocalRanks / cases);
    }
    return result;
  }
}
