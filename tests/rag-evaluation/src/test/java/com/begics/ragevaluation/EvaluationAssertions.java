package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Response;
import java.io.IOException;

/** Shared checks for live evaluation responses. */
final class EvaluationAssertions {
  private static final ObjectMapper JSON = new ObjectMapper();

  private EvaluationAssertions() {}

  static void assertProvider(EvaluationSuites.Suite suite, JsonNode pipeline) {
    assertProvider(suite, pipeline, System.getenv("RAG_LOCAL_ANSWERS_MODEL"));
  }

  /**
   * With a local answer model named for the run, the deployment must answer with exactly that model; without one it
   * must answer with Infomaniak. So a run never measures another model than the one it was started for.
   */
  static void assertProvider(EvaluationSuites.Suite suite, JsonNode pipeline, String localAnswerModel) {
    boolean local = localAnswerModel != null && !localAnswerModel.isBlank();
    switch (suite.provider()) {
      case INFOMANIAK -> {
        assertEquals("Infomaniak AI", pipeline.path("provider").asText());
        assertEquals((local ? "Local " : "") + "OpenAI-compatible Chat Completions API",
            pipeline.path("chatService").asText());
        if (local) assertEquals(localAnswerModel.strip(), pipeline.path("chatModel").asText());
        assertEquals("OpenAI-compatible Embeddings API", pipeline.path("embeddingService").asText());
        assertEquals("Cohere-compatible Rerank API", pipeline.path("rerankService").asText());
      }
    }
  }

  static void assertProvider(String suite, JsonNode pipeline) {
    assertProvider(EvaluationSuites.require(suite), pipeline);
  }

  static void assertSource(JsonNode response, String expected) {
    boolean found = false;
    for (JsonNode source : response.path("sources")) {
      if (source.path("source").asText().endsWith(expected)) {
        found = true;
        break;
      }
    }
    assertTrue(found, "Expected response to cite source " + expected + ".");
  }

  /**
   * True when the answer declines for lack of evidence, in English, German or French; model answers word this in many
   * ways ("the sources do not provide information", "ne fournissent pas", "keine Angaben").
   */
  static boolean isAbstention(String answer) {
    return answer.toLowerCase(java.util.Locale.ROOT).matches("(?s).*("
        + "does not contain information|could not find|not (available|provided|given|mentioned|specified|stated)"
        + "|not enough information|not provide enough information|don't know|cannot determine|could not verify"
        + "|(do|does|did) not (provide|state|mention|specify|include|contain|say|give)"
        + "|no information|no mention|there is no (record|information|indication)"
        + "|ne (fournissent|fournit|contiennent|contient|mentionnent|mentionne|précisent|précise|indiquent|indique) pas"
        + "|n'(indiquent|indique|mentionnent|mentionne|existe) pas|pas assez d'informations|aucune information|n'est pas (indiqué|mentionné|précisé)e?"
        + "|keine (angaben|informationen|angabe)|nicht (angegeben|erwähnt|genannt|enthalten)|enthalten keine"
        + "|geben keine auskunft).*");
  }

  static void assertCompletedTool(JsonNode response, String expected) {
    assertTrue(hasStep(response, expected, "completed"), "Expected tool to complete: " + expected);
  }

  static boolean hasStep(JsonNode response, String expectedTool, String expectedStatus) {
    for (JsonNode step : response.path("steps")) {
      if (expectedTool.equals(step.path("tool").asText())
          && expectedStatus.equals(step.path("status").asText())) return true;
    }
    return false;
  }

  /** The UI asks through the streaming endpoints; the verified answer is the data of the result event. */
  static JsonNode readStreamResult(Response response) {
    String marker = "event: result\ndata:";
    String text = response.text().replace("\r\n", "\n");
    int start = text.lastIndexOf(marker);
    assertTrue(start >= 0, "The streamed browser query must end with a result event.");
    String data = text.substring(start + marker.length());
    int end = data.indexOf("\n");
    try {
      return JSON.readTree(end < 0 ? data : data.substring(0, end));
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the streamed browser result.", exception);
    }
  }

}
