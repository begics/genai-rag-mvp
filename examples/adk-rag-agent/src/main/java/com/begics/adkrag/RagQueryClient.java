package com.begics.adkrag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class RagQueryClient {
  private static final int MAX_QUESTION_LENGTH = 10_000;
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);
  private static final ObjectMapper JSON = new ObjectMapper();

  private final HttpClient httpClient;
  private final URI queryUri;
  private final URI agentQueryUri;
  private final String accessToken;
  private final UUID workspaceId;

  public RagQueryClient(URI baseUri, String accessToken, UUID workspaceId) {
    this.queryUri = endpointUri(baseUri, "/api/query");
    this.agentQueryUri = endpointUri(baseUri, "/api/agent/query");
    this.accessToken = requireAccessToken(accessToken);
    this.workspaceId = java.util.Objects.requireNonNull(workspaceId, "workspaceId");
    this.httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  public ToolResult query(String question) {
    return query(queryUri, question, false);
  }

  public ToolResult agentQuery(String question) {
    return query(agentQueryUri, question, true);
  }

  private ToolResult query(URI uri, String question, boolean agentic) {
    if (question == null || question.isBlank() || question.length() > MAX_QUESTION_LENGTH) {
      return ToolResult.error("The question must contain between 1 and 10,000 characters.");
    }
    try {
      String body = JSON.writeValueAsString(Map.of("question", question));
      HttpRequest request = HttpRequest.newBuilder(uri)
          .timeout(REQUEST_TIMEOUT)
          .header("Authorization", "Bearer " + accessToken)
          .header("X-Workspace-ID", workspaceId.toString())
          .header("Content-Type", "application/json")
          .header("Accept", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body))
          .build();
      HttpResponse<String> response = httpClient.send(
          request, HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
      if (response.statusCode() != 200) {
        return ToolResult.error(errorMessage(response.statusCode()));
      }
      return parseResponse(response.body(), agentic);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      return ToolResult.error("The RAG request was interrupted. Do not answer without a successful workspace search.");
    } catch (IOException | RuntimeException exception) {
      return ToolResult.error("The RAG service could not be reached or returned an invalid response.");
    }
  }

  private static ToolResult parseResponse(String body, boolean agentic) throws IOException {
    JsonNode response = JSON.readTree(body);
    JsonNode answerNode = response == null ? null : response.get("answer");
    JsonNode sourcesNode = response == null ? null : response.get("sources");
    if (answerNode == null || !answerNode.isTextual() || sourcesNode == null || !sourcesNode.isArray()) {
      throw new IOException("Unexpected RAG response");
    }

    List<Citation> citations = new ArrayList<>();
    for (JsonNode source : sourcesNode) {
      JsonNode documentId = source.get("documentId");
      JsonNode name = source.get("source");
      JsonNode chunk = source.get("chunk");
      JsonNode pageNumber = source.get("pageNumber");
      if (documentId == null || !documentId.isTextual() || name == null || !name.isTextual()
          || chunk == null || !chunk.canConvertToInt()) {
        throw new IOException("Unexpected RAG citation");
      }
      citations.add(new Citation(documentId.asText(), name.asText(), chunk.asInt(),
          pageNumber != null && pageNumber.canConvertToInt() ? pageNumber.asInt() : null));
    }
    String answer = answerNode.asText();
    if (answer.isBlank()) {
      throw new IOException("Empty RAG answer");
    }
    List<AgentStep> agentSteps = agentic ? parseAgentSteps(response.get("steps")) : List.of();
    return citations.isEmpty()
        ? ToolResult.abstained(answer, agentSteps)
        : ToolResult.answered(answer, List.copyOf(citations), agentSteps);
  }

  private static List<AgentStep> parseAgentSteps(JsonNode stepsNode) throws IOException {
    if (stepsNode == null || !stepsNode.isArray()) {
      throw new IOException("Unexpected RAG agent steps");
    }
    List<AgentStep> steps = new ArrayList<>();
    for (JsonNode step : stepsNode) {
      JsonNode tool = step.get("tool");
      JsonNode status = step.get("status");
      JsonNode title = step.get("title");
      JsonNode detail = step.get("detail");
      JsonNode durationMillis = step.get("durationMillis");
      if (tool == null || !tool.isTextual() || status == null || !status.isTextual()
          || title == null || !title.isTextual() || detail == null || !detail.isTextual()
          || durationMillis == null || !durationMillis.canConvertToLong()
          || durationMillis.asLong() < 0) {
        throw new IOException("Unexpected RAG agent step");
      }
      steps.add(new AgentStep(tool.asText(), status.asText(), title.asText(), detail.asText(),
          durationMillis.asLong()));
    }
    return List.copyOf(steps);
  }

  private static String errorMessage(int statusCode) {
    if (statusCode == 401 || statusCode == 403) {
      return "The RAG service rejected the access token or workspace (HTTP " + statusCode
          + "). Ask the operator to check the token and workspace access.";
    }
    return "The RAG service returned HTTP " + statusCode + ". Do not answer without a successful workspace search.";
  }

  private static URI endpointUri(URI baseUri, String endpointPath) {
    java.util.Objects.requireNonNull(baseUri, "baseUri");
    String scheme = baseUri.getScheme();
    String host = baseUri.getHost();
    if (!baseUri.isAbsolute() || host == null || baseUri.getUserInfo() != null
        || baseUri.getQuery() != null || baseUri.getFragment() != null
        || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
      throw new IllegalArgumentException("RAG_API_BASE_URL must be an HTTP(S) origin or base path.");
    }
    if ("http".equalsIgnoreCase(scheme) && !isLoopbackName(host)) {
      throw new IllegalArgumentException("Plain HTTP is allowed only for a loopback RAG endpoint.");
    }
    String path = baseUri.getPath() == null ? "" : baseUri.getPath().replaceAll("/+$", "");
    try {
      return new URI(scheme, null, host, baseUri.getPort(), path + endpointPath, null, null);
    } catch (java.net.URISyntaxException exception) {
      throw new IllegalArgumentException("Invalid RAG_API_BASE_URL.", exception);
    }
  }

  private static boolean isLoopbackName(String host) {
    String normalized = host.toLowerCase(java.util.Locale.ROOT);
    return normalized.equals("localhost") || normalized.endsWith(".localhost")
        || normalized.equals("127.0.0.1") || normalized.equals("[::1]") || normalized.equals("::1");
  }

  private static String requireAccessToken(String value) {
    if (value == null || value.isBlank() || value.regionMatches(true, 0, "Bearer ", 0, 7)
        || value.chars().anyMatch(Character::isWhitespace)) {
      throw new IllegalArgumentException("RAG_ACCESS_TOKEN must be a raw access token.");
    }
    return value;
  }

  public record Citation(String documentId, String source, int chunk, Integer pageNumber) {}

  public record AgentStep(
      String tool, String status, String title, String detail, long durationMillis) {}

  public record ToolResult(
      String status, String answer, List<Citation> citations, List<AgentStep> steps, String message) {
    static ToolResult answered(String answer, List<Citation> citations) {
      return answered(answer, citations, List.of());
    }

    static ToolResult answered(String answer, List<Citation> citations, List<AgentStep> steps) {
      return new ToolResult("answered", answer, citations, steps, null);
    }

    static ToolResult abstained(String answer) {
      return abstained(answer, List.of());
    }

    static ToolResult abstained(String answer, List<AgentStep> steps) {
      return new ToolResult("abstained", answer, List.of(), steps,
          "No supporting passages were returned. Do not answer from general knowledge.");
    }

    static ToolResult error(String message) {
      return new ToolResult("error", null, List.of(), List.of(), message);
    }

    public Map<String, Object> asToolOutput() {
      Map<String, Object> output = new LinkedHashMap<>();
      output.put("status", status);
      if (answer != null) {
        output.put("answer", answer);
      }
      if (!citations.isEmpty()) {
        output.put("citations", citations.stream().map(citation -> {
          Map<String, Object> value = new LinkedHashMap<>();
          value.put("documentId", citation.documentId());
          value.put("source", citation.source());
          value.put("chunk", citation.chunk());
          if (citation.pageNumber() != null) {
            value.put("pageNumber", citation.pageNumber());
          }
          return value;
        }).toList());
      }
      if (!steps.isEmpty()) {
        output.put("agentSteps", steps.stream().map(step -> {
          Map<String, Object> value = new LinkedHashMap<>();
          value.put("tool", step.tool());
          value.put("status", step.status());
          value.put("title", step.title());
          value.put("detail", step.detail());
          value.put("durationMillis", step.durationMillis());
          return value;
        }).toList());
      }
      output.put("instruction", message != null ? message :
          "Use only this server-verified answer and cite its source/chunk references. Do not add unsupported claims.");
      return Map.copyOf(output);
    }
  }
}
