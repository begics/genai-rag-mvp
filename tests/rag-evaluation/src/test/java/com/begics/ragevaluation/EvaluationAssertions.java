package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Response;
import java.io.IOException;
import java.util.Set;

/** Shared checks for live evaluation responses. */
final class EvaluationAssertions {
  private static final ObjectMapper JSON = new ObjectMapper();

  private EvaluationAssertions() {}

  static void assertProvider(String suite, JsonNode pipeline) {
    if (suite.endsWith("-local") || "rag".equals(suite) || "agent".equals(suite)
        || "hslu".equals(suite) || "ragas".equals(suite)
        || "local-model-browser".equals(suite) || "ollama-context".equals(suite)) {
      String routes = pipeline.toString().toLowerCase();
      assertFalse(routes.contains("infomaniak"), "Local evaluation refuses any Infomaniak pipeline route.");
      assertEquals("Local Ollama", pipeline.path("provider").asText(),
          "Local evaluation requires RAG_PROVIDER=ollama.");
      assertEquals("Ollama embeddings API", pipeline.path("embeddingService").asText());
      assertEquals("Ollama chat API", pipeline.path("chatService").asText());
      assertTrue(Set.of("Local llama.cpp reranking API", "Local Ollama cross-encoder reranking API")
              .contains(pipeline.path("rerankService").asText()),
          "Local evaluation requires a local reranker.");
      assertTrue(pipeline.path("agentPlanner").asText().startsWith("Local Gemma"),
          "Local evaluation requires the local Gemma planner.");
    } else if (suite.endsWith("-live") || suite.startsWith("preprod-")) {
      assertEquals("Infomaniak AI", pipeline.path("provider").asText());
      assertEquals("OpenAI-compatible Chat Completions API", pipeline.path("chatService").asText());
      assertEquals("OpenAI-compatible Embeddings API", pipeline.path("embeddingService").asText());
      assertEquals("Cohere-compatible Rerank API", pipeline.path("rerankService").asText());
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

  enum ComparisonCheck {
    OK, NOT_SELECTED, ORIGINAL_MISSING, SKIPPED, MISSING_RESULT, WRONG_DOCUMENTS, WRONG_DIRECTIONAL_DIFF
  }

  static ComparisonCheck checkLeavePolicyComparison(JsonNode response) {
    JsonNode details = response.path("comparison");
    if (!details.isObject()) {
      for (JsonNode step : response.path("steps")) {
        if (!"document-compare".equals(step.path("tool").asText())) continue;
        if ("not-needed".equals(step.path("status").asText())) return ComparisonCheck.NOT_SELECTED;
        if ("skipped".equals(step.path("status").asText())) {
          if ("Skipped because the original file of a selected document is not stored."
              .equals(step.path("detail").asText())) return ComparisonCheck.ORIGINAL_MISSING;
          return ComparisonCheck.SKIPPED;
        }
      }
      return ComparisonCheck.MISSING_RESULT;
    }
    String first = details.path("firstFilename").asText();
    String second = details.path("secondFilename").asText();
    boolean chronological = first.equals("leave-policy-2025.txt") && second.equals("leave-policy-2026.txt");
    boolean reversed = first.equals("leave-policy-2026.txt") && second.equals("leave-policy-2025.txt");
    if (!chronological && !reversed) return ComparisonCheck.WRONG_DOCUMENTS;
    String removed = chronological ? "10 calendar days" : "5 calendar days";
    String added = chronological ? "5 calendar days" : "10 calendar days";
    return containsText(details.path("removedParagraphs"), removed)
        && containsText(details.path("addedParagraphs"), added)
        && !containsText(details.path("removedParagraphs"), added)
        && !containsText(details.path("addedParagraphs"), removed)
        ? ComparisonCheck.OK : ComparisonCheck.WRONG_DIRECTIONAL_DIFF;
  }

  private static boolean containsText(JsonNode array, String expected) {
    if (!array.isArray()) return false;
    for (JsonNode value : array) {
      if (value.asText().contains(expected)) return true;
    }
    return false;
  }
}
