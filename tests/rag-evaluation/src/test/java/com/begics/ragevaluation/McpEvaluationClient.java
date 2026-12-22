package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal JSON-RPC 2.0 client for the application's streamable HTTP MCP endpoint ({@code /api/mcp}, protocol
 * {@value #PROTOCOL_VERSION}). Kept transport-agnostic so unit tests can verify protocol and error handling offline.
 */
final class McpEvaluationClient {
  static final String PROTOCOL_VERSION = "2025-06-18";
  private static final ObjectMapper JSON = new ObjectMapper();

  @FunctionalInterface
  interface Transport {
    HttpReply post(JsonNode payload) throws IOException;
  }

  record HttpReply(int status, String body) {}

  record InitializeResult(String protocolVersion, String serverName, String serverVersion, boolean supportsTools) {}

  record ToolDescriptor(String name, String description, JsonNode inputSchema) {}

  record ToolResult(String text, boolean isError) {}

  record SearchHit(String source, int passage, double score, String text) {}

  record AskSource(String source, int passage, String excerpt) {}

  record AskResult(String answer, List<AskSource> sources) {}

  static final class McpProtocolException extends RuntimeException {
    private final int code;

    McpProtocolException(int code, String message) {
      super("MCP protocol error " + code + ": " + message);
      this.code = code;
    }

    int code() {
      return code;
    }
  }

  private final Transport transport;
  private final AtomicInteger nextId = new AtomicInteger(1);

  McpEvaluationClient(Transport transport) {
    this.transport = transport;
  }

  static McpEvaluationClient fromSession(RagEvaluationSession session) {
    return new McpEvaluationClient(payload -> {
      JsonNode response = session.postMcp(payload);
      return new HttpReply(response.path("status").asInt(), response.path("text").asText(""));
    });
  }

  InitializeResult initialize() throws IOException {
    ObjectNode params = JSON.createObjectNode();
    params.put("protocolVersion", PROTOCOL_VERSION);
    params.putObject("capabilities");
    params.putObject("clientInfo")
        .put("name", "rag-evaluation-mcp-client")
        .put("version", "1");
    JsonNode result = call("initialize", params);
    String version = result.path("protocolVersion").asText("");
    if (version.isBlank()) {
      throw new IllegalStateException("MCP initialize response omitted protocolVersion.");
    }
    JsonNode serverInfo = result.path("serverInfo");
    boolean supportsTools = result.path("capabilities").has("tools");
    sendNotification("notifications/initialized");
    return new InitializeResult(version, serverInfo.path("name").asText(""),
        serverInfo.path("version").asText(""), supportsTools);
  }

  void ping() throws IOException {
    call("ping", JSON.createObjectNode());
  }

  List<ToolDescriptor> listTools() throws IOException {
    JsonNode result = call("tools/list", JSON.createObjectNode());
    List<ToolDescriptor> tools = new ArrayList<>();
    for (JsonNode item : result.path("tools")) {
      tools.add(new ToolDescriptor(item.path("name").asText(""),
          item.path("description").asText(""), item.path("inputSchema")));
    }
    return tools;
  }

  ToolResult callTool(String name, Map<String, Object> arguments) throws IOException {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", name);
    params.set("arguments", JSON.valueToTree(arguments == null ? Map.of() : arguments));
    JsonNode result = call("tools/call", params);
    boolean isError = result.path("isError").asBoolean(false);
    StringBuilder text = new StringBuilder();
    for (JsonNode content : result.path("content")) {
      if ("text".equals(content.path("type").asText())) {
        if (!text.isEmpty()) text.append('\n');
        text.append(content.path("text").asText(""));
      }
    }
    return new ToolResult(text.toString(), isError);
  }

  List<SearchHit> searchWorkspace(String query, int limit) throws IOException {
    ToolResult result = callTool("search_workspace", Map.of("query", query, "limit", limit));
    if (result.isError()) {
      throw new IllegalStateException("search_workspace returned isError=true: " + result.text());
    }
    JsonNode body = JSON.readTree(result.text());
    List<SearchHit> hits = new ArrayList<>();
    for (JsonNode item : body.path("results")) {
      hits.add(new SearchHit(item.path("source").asText(""),
          item.path("passage").asInt(), item.path("score").asDouble(), item.path("text").asText("")));
    }
    return hits;
  }

  AskResult ask(String question) throws IOException {
    ToolResult result = callTool("ask", Map.of("question", question));
    if (result.isError()) {
      throw new IllegalStateException("ask returned isError=true: " + result.text());
    }
    JsonNode body = JSON.readTree(result.text());
    List<AskSource> sources = new ArrayList<>();
    for (JsonNode item : body.path("sources")) {
      sources.add(new AskSource(item.path("source").asText(""),
          item.path("passage").asInt(), item.path("excerpt").asText("")));
    }
    return new AskResult(body.path("answer").asText(""), sources);
  }

  private void sendNotification(String method) throws IOException {
    ObjectNode request = JSON.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("method", method);
    HttpReply reply = transport.post(request);
    if (reply.status() != 202 && reply.status() != 200 && reply.status() != 204) {
      throw new IllegalStateException("MCP notification '" + method + "' returned HTTP " + reply.status() + ".");
    }
  }

  private JsonNode call(String method, JsonNode params) throws IOException {
    int id = nextId.getAndIncrement();
    ObjectNode request = JSON.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("id", id);
    request.put("method", method);
    if (params != null && !params.isEmpty()) {
      request.set("params", params);
    }
    HttpReply reply = transport.post(request);
    if (reply.status() != 200) {
      throw new IllegalStateException("MCP method '" + method + "' returned HTTP " + reply.status() + ".");
    }
    JsonNode envelope = JSON.readTree(reply.body());
    if (!"2.0".equals(envelope.path("jsonrpc").asText(""))) {
      throw new IllegalStateException("MCP response omitted jsonrpc=2.0 for method '" + method + "'.");
    }
    JsonNode responseId = envelope.get("id");
    if (responseId == null || !responseId.isIntegralNumber() || responseId.asInt() != id) {
      throw new IllegalStateException("MCP response id mismatch for method '" + method + "': expected " + id
          + ", got " + responseId);
    }
    if (envelope.hasNonNull("error")) {
      JsonNode error = envelope.get("error");
      throw new McpProtocolException(error.path("code").asInt(-1), error.path("message").asText(""));
    }
    if (!envelope.has("result")) {
      throw new IllegalStateException("MCP response omitted result for method '" + method + "'.");
    }
    return envelope.get("result");
  }
}
