package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class McpEvaluationTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void registersPaidOptInSuiteWithSyntheticDataset() throws Exception {
    var suite = EvaluationSuites.require("mcp-live");
    assertEquals(EvaluationSuites.Handler.MCP, suite.handler());
    assertEquals(EvaluationSuites.Cost.PAID, suite.cost());
    JsonNode dataset = McpEvaluation.loadDataset();
    assertTrue(dataset.path("documents").size() >= 2);
    assertTrue(dataset.path("searches").size() >= 2);
    assertTrue(dataset.path("questions").size() >= 3);
  }

  @Test
  void evaluatesFullMcpLifecycleAndProducesReport() throws Exception {
    JsonNode dataset = McpEvaluation.loadDataset();
    AtomicBoolean notifiedInitialized = new AtomicBoolean(false);
    McpEvaluationClient client = new McpEvaluationClient(stubServer(notifiedInitialized, false));

    var result = McpEvaluation.evaluate(client, dataset, null);
    McpEvaluation.assertPassed(result);
    assertTrue(notifiedInitialized.get(), "Client must send notifications/initialized after initialize.");

    ObjectNode report = McpEvaluation.report(result);
    assertEquals(McpEvaluationClient.PROTOCOL_VERSION, report.path("server").path("protocolVersion").asText());
    assertEquals(2, report.path("summary").path("searchesMatched").asInt());
    assertEquals(3, report.path("summary").path("questionsCorrect").asInt());
    assertEquals(1, report.path("summary").path("abstentionsCorrect").asInt());
  }

  @Test
  void failsWhenAnswerIsWrongOrMissingSource() throws Exception {
    JsonNode dataset = McpEvaluation.loadDataset();
    McpEvaluationClient client = new McpEvaluationClient(stubServer(new AtomicBoolean(), true));

    var result = McpEvaluation.evaluate(client, dataset, null);
    assertThrows(AssertionError.class, () -> McpEvaluation.assertPassed(result));
  }

  @Test
  void distinguishesProtocolErrorsFromToolErrors() {
    McpEvaluationClient client = new McpEvaluationClient(payload -> {
      int id = payload.path("id").asInt();
      if ("tools/call".equals(payload.path("method").asText())) {
        String name = payload.path("params").path("name").asText();
        if ("unknown_tool".equals(name)) {
          return new McpEvaluationClient.HttpReply(200,
              "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"error\":{\"code\":-32602,\"message\":\"Unknown tool\"}}");
        }
        return new McpEvaluationClient.HttpReply(200,
            "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Argument 'question' is required\"}],\"isError\":true}}");
      }
      return new McpEvaluationClient.HttpReply(500, "");
    });

    var protocolFailure = assertThrows(McpEvaluationClient.McpProtocolException.class,
        () -> client.callTool("unknown_tool", Map.of()));
    assertEquals(-32602, protocolFailure.code());

    var toolFailure = assertDoesNotThrow(() -> client.callTool("ask", Map.of()));
    assertTrue(toolFailure.isError());
    assertTrue(toolFailure.text().contains("question"));
  }

  @Test
  void rejectsMismatchedResponseIdAndInvalidEnvelope() {
    McpEvaluationClient badId = new McpEvaluationClient(payload ->
        new McpEvaluationClient.HttpReply(200, "{\"jsonrpc\":\"2.0\",\"id\":999,\"result\":{}}"));
    assertThrows(IllegalStateException.class, badId::ping);

    McpEvaluationClient badEnvelope = new McpEvaluationClient(payload ->
        new McpEvaluationClient.HttpReply(200, "{\"id\":" + payload.path("id").asInt() + ",\"result\":{}}"));
    assertThrows(IllegalStateException.class, badEnvelope::ping);
  }

  private static McpEvaluationClient.ToolResult assertDoesNotThrow(
      org.junit.jupiter.api.function.ThrowingSupplier<McpEvaluationClient.ToolResult> supplier) {
    return org.junit.jupiter.api.Assertions.assertDoesNotThrow(supplier);
  }

  private static McpEvaluationClient.Transport stubServer(AtomicBoolean notifiedInitialized, boolean wrongAnswer) {
    return payload -> {
      String method = payload.path("method").asText();
      if ("notifications/initialized".equals(method)) {
        assertFalse(payload.has("id"), "Notification must not include an id");
        notifiedInitialized.set(true);
        return new McpEvaluationClient.HttpReply(202, "");
      }
      int id = payload.path("id").asInt();
      ObjectNode envelope = JSON.createObjectNode();
      envelope.put("jsonrpc", "2.0");
      envelope.put("id", id);
      switch (method) {
        case "initialize" -> envelope.set("result", JSON.valueToTree(Map.of(
            "protocolVersion", McpEvaluationClient.PROTOCOL_VERSION,
            "capabilities", Map.of("tools", Map.of()),
            "serverInfo", Map.of("name", "genai-rag-mvp", "version", "1"))));
        case "ping" -> envelope.putObject("result");
        case "tools/list" -> envelope.set("result", JSON.valueToTree(Map.of("tools", List.of(
            Map.of("name", "search_workspace", "description", "search", "inputSchema", Map.of("type", "object")),
            Map.of("name", "ask", "description", "ask", "inputSchema", Map.of("type", "object")),
            Map.of("name", "catalog_search", "description", "catalog", "inputSchema", Map.of("type", "object"))))));
        case "tools/call" -> {
          String tool = payload.path("params").path("name").asText();
          JsonNode args = payload.path("params").path("arguments");
          String text;
          boolean isError = false;
          if ("search_workspace".equals(tool)) {
            String query = args.path("query").asText("");
            String source = query.contains("Severity-1") ? "mcp-support-sla.txt" : "mcp-retention-policy.txt";
            text = JSON.writeValueAsString(Map.of("results", List.of(
                Map.of("documentId", "doc-1", "source", source, "passage", 1, "score", 0.9, "text", "excerpt"))));
          } else if ("ask".equals(tool)) {
            String question = args.path("question").asText("").strip();
            if (question.isEmpty()) {
              text = "Argument 'question' is required";
              isError = true;
            } else if (question.contains("dividend")) {
              text = JSON.writeValueAsString(Map.of(
                  "answer", "I could not find this information in the provided documents.", "sources", List.of()));
            } else if (wrongAnswer) {
              text = JSON.writeValueAsString(Map.of("answer", "Unknown value.", "sources", List.of()));
            } else if (question.contains("Severity-1")) {
              text = JSON.writeValueAsString(Map.of(
                  "answer", "Initial response is required within 30 minutes.",
                  "sources", List.of(Map.of("source", "mcp-support-sla.txt", "passage", 1, "excerpt", "30 minutes"))));
            } else {
              text = JSON.writeValueAsString(Map.of(
                  "answer", "Audit logs are retained for 365 days.",
                  "sources", List.of(Map.of("source", "mcp-retention-policy.txt", "passage", 1, "excerpt", "365 days"))));
            }
          } else {
            envelope.set("error", JSON.valueToTree(Map.of("code", -32602, "message", "Unknown tool")));
            return new McpEvaluationClient.HttpReply(200, JSON.writeValueAsString(envelope));
          }
          envelope.set("result", JSON.valueToTree(Map.of(
              "content", List.of(Map.of("type", "text", "text", text)),
              "isError", isError)));
        }
        default -> envelope.set("error", JSON.valueToTree(Map.of("code", -32601, "message", "Method not found")));
      }
      return new McpEvaluationClient.HttpReply(200, JSON.writeValueAsString(envelope));
    };
  }
}
