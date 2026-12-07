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

  static void assertProvider(String suite, JsonNode pipeline) {
    if ("offline-smoke".equals(suite)) {
      String routes = pipeline.toString().toLowerCase();
      assertFalse(routes.contains("infomaniak"), "Offline smoke refuses remote model routes.");
      assertEquals("Offline demo mode", pipeline.path("provider").asText());
      assertEquals("Deterministic local embedding implementation", pipeline.path("embeddingService").asText());
      assertEquals("No external chat LLM call", pipeline.path("chatService").asText());
      assertEquals("No external reranker call", pipeline.path("rerankService").asText());
      assertEquals("Deterministic local single-query planner · no provider calls",
          pipeline.path("agentPlanner").asText());
    } else if (suite.endsWith("-live") || suite.startsWith("preprod-")
        || "test-users".equals(suite) || "github-login".equals(suite)) {
      assertEquals("Infomaniak AI", pipeline.path("provider").asText());
      assertEquals("OpenAI-compatible Chat Completions API", pipeline.path("chatService").asText());
      assertEquals("OpenAI-compatible Embeddings API", pipeline.path("embeddingService").asText());
      assertEquals("Cohere-compatible Rerank API", pipeline.path("rerankService").asText());
    } else {
      throw new IllegalArgumentException("No provider contract for evaluation suite: " + suite);
    }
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

  static boolean isAbstention(String answer) {
    return answer.toLowerCase().matches("(?s).*(does not contain information|could not find|not (available|provided|given)"
        + "|not enough information|not provide enough information|don't know|cannot determine|could not verify).*");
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
