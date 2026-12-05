package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DojPdfGoldenSeedTest {
  @Test
  void seedsHaveUniqueIdsVerifiedPageBoundsAndExplicitTextOnlyExpectations() throws IOException {
    try (var input = getClass().getResourceAsStream("/golden/doj-pdf-seed-v1.json")) {
      assertNotNull(input);
      JsonNode seed = new ObjectMapper().readTree(input);
      assertEquals(1, seed.path("version").asInt());
      Map<String, JsonNode> documents = new HashMap<>();
      for (JsonNode document : seed.path("documents")) {
        assertNull(documents.put(document.path("id").asText(), document));
        assertTrue(document.path("sha256").asText().matches("[a-f0-9]{64}"));
        assertTrue(document.path("path").asText().matches("data-set-[0-9]+/EFTA[0-9]{8}\\.pdf"));
      }
      assertEquals(6, documents.size());
      var ids = new HashSet<String>();
      int negatives = 0;
      for (JsonNode item : seed.path("cases")) {
        assertTrue(ids.add(item.path("id").asText()));
        JsonNode document = documents.get(item.path("document").asText());
        assertNotNull(document);
        assertTrue(item.path("physicalPage").asInt() >= 1);
        assertTrue(item.path("physicalPage").asInt() <= document.path("pages").asInt());
        assertTrue(item.path("evidence").asText().matches("EFTA[0-9]{8}"));
        assertFalse(item.path("question").asText().isBlank());
        if (item.path("negative").asBoolean()) {
          negatives++;
          assertEquals(AbstentionEvaluation.UNKNOWN, item.path("expected").asText());
          assertTrue(item.path("question").asText().contains("only"));
        } else {
          assertEquals(item.path("evidence").asText(), item.path("expected").asText());
        }
      }
      assertEquals(20, ids.size());
      assertEquals(6, negatives);
      assertEquals(2, seed.path("ocrReview").size());
      seed.path("ocrReview").forEach(review ->
          assertEquals("VISUAL_REVIEW_REQUIRED", review.path("status").asText()));
    }
  }
}
