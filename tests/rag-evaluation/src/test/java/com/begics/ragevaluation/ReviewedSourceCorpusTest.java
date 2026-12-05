package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class ReviewedSourceCorpusTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String CONTENT = "Evaluation scope: {project}.\n" + "Public source text. ".repeat(150);

  private static ObjectNode promotion() throws Exception {
    var data = JSON.createObjectNode().put("schemaVersion", 1).put("reviewStatus", "APPROVED")
        .put("reviewer", "Reviewer Name").put("reviewedAt", "2026-12-05T11:00:00+00:00");
    data.putArray("sources").addObject().put("fixture", "source-1").put("fixtureSha256", HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(CONTENT.getBytes(StandardCharsets.UTF_8))));
    var corpus = data.putObject("corpus").put("version", 1).put("description", "Reviewed public sources");
    corpus.putArray("documents").addObject().put("id", "source-1").put("content", CONTENT);
    var cases = corpus.putArray("cases");
    var positive = cases.addObject().put("id", "p").put("category", "public-source-fact")
        .put("question", "Scope {project}: which text?").put("negative", false).put("rationale", "Reviewed.");
    positive.putArray("required").add("Public source text");
    positive.putArray("evidence").add("source-1");
    var negative = cases.addObject().put("id", "n").put("category", "unmeasured-application-fact")
        .put("question", "Scope {project}: measured p99?").put("negative", true).put("rationale", "Not in source.");
    negative.putArray("required");
    negative.putArray("evidence").add("source-1");
    return data;
  }

  @Test
  void loadsAnApprovedPromotionWithPagesLongerThanSyntheticFixtures() throws Exception {
    assertTrue(CONTENT.length() > 2000);
    var corpus = ReviewedSourceCorpus.corpus(promotion());
    assertEquals(2, corpus.cases().size());
    assertThrows(IllegalArgumentException.class, () -> AbstentionEvaluation.validateCorpus(corpus));
  }

  @Test
  void rejectsUnreviewedAnonymousTamperedOversizedAndOneSidedPromotions() throws Exception {
    var unreviewed = promotion().put("reviewStatus", "REVIEW_REQUIRED");
    var anonymous = promotion().put("reviewer", " ");
    var tampered = promotion();
    ((ObjectNode) tampered.path("corpus").path("documents").get(0)).put("content", CONTENT + " Added claim.");
    var oversized = promotion();
    ((ObjectNode) oversized.path("corpus").path("documents").get(0)).put("content", "x".repeat(8001));
    var onlyPositives = promotion();
    ((com.fasterxml.jackson.databind.node.ArrayNode) onlyPositives.path("corpus").path("cases")).remove(1);
    for (var invalid : new ObjectNode[] {unreviewed, anonymous, tampered, oversized, onlyPositives}) {
      assertThrows(IllegalArgumentException.class, () -> ReviewedSourceCorpus.corpus(invalid));
    }
  }

  @Test
  void aMissingFileSettingFailsBeforeAnyRequest() {
    assertThrows(IllegalStateException.class, () -> ReviewedSourceCorpus.load(" "));
    assertThrows(IOException.class, () -> ReviewedSourceCorpus.load("/nonexistent/reviewed.json"));
  }
}
