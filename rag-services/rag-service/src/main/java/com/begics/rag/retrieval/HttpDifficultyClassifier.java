package com.begics.rag.retrieval;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Pluggable loopback-only HTTP classifier client (for example, a locally served LoRA-adapted small model).
 * Sends {@code {"question":"..."}} and strictly validates {@code {"difficulty":"SIMPLE|MODERATE|COMPLEX",
 * "confidence":0.0..1.0,"reason":"..."}}.
 */
public final class HttpDifficultyClassifier implements DifficultyClassifier {
  public static final String NAME = "http";

  private final URI endpoint;
  private final Duration timeout;
  private final HttpClient client;
  private final ObjectMapper objectMapper;

  public HttpDifficultyClassifier(URI endpoint, Duration timeout, ObjectMapper objectMapper) {
    this.endpoint = requireLoopback(endpoint);
    if (timeout == null || timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("Router HTTP timeout must be positive");
    }
    this.timeout = timeout;
    this.objectMapper = objectMapper;
    this.client = HttpClient.newBuilder()
        .connectTimeout(timeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(ProxySelector.of(null))
        .build();
  }

  @Override
  public DifficultyDecision classify(String question) {
    try {
      String payload = objectMapper.writeValueAsString(Map.of("question", question == null ? "" : question));
      HttpRequest request = HttpRequest.newBuilder(endpoint)
          .timeout(timeout)
          .header("Content-Type", "application/json")
          .header("Accept", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(payload))
          .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        throw new IllegalStateException("Local difficulty classifier returned HTTP " + response.statusCode());
      }
      return parseResponse(response.body());
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Local difficulty classifier request interrupted", failure);
    } catch (IOException | JacksonException failure) {
      throw new IllegalStateException("Local difficulty classifier request failed", failure);
    }
  }

  DifficultyDecision parseResponse(String body) {
    if (body == null || body.isBlank()) {
      throw new IllegalStateException("Local difficulty classifier returned an empty body");
    }
    JsonNode root;
    try {
      root = objectMapper.readTree(body);
    } catch (JacksonException failure) {
      throw new IllegalStateException("Local difficulty classifier returned invalid JSON", failure);
    }
    if (root == null || !root.isObject()) {
      throw new IllegalStateException("Local difficulty classifier response must be a JSON object");
    }
    JsonNode difficultyNode = root.get("difficulty");
    if (difficultyNode == null || !difficultyNode.isString()) {
      throw new IllegalStateException("Local difficulty classifier response is missing string 'difficulty'");
    }
    Difficulty difficulty;
    try {
      difficulty = Difficulty.valueOf(difficultyNode.asString().strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException unknown) {
      throw new IllegalStateException("Local difficulty classifier returned unknown difficulty: "
          + difficultyNode.asString());
    }
    JsonNode confidenceNode = root.get("confidence");
    if (confidenceNode == null || !confidenceNode.isNumber()) {
      throw new IllegalStateException("Local difficulty classifier response is missing numeric 'confidence'");
    }
    double confidence = confidenceNode.asDouble();
    if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
      throw new IllegalStateException("Local difficulty classifier confidence must be between 0.0 and 1.0");
    }
    JsonNode reasonNode = root.get("reason");
    String reason = (reasonNode != null && reasonNode.isString()) ? reasonNode.asString() : "";
    return new DifficultyDecision(difficulty, confidence, NAME, reason);
  }

  public static URI requireLoopback(URI uri) {
    if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
      throw new IllegalArgumentException("RAG_ROUTER_ENDPOINT must be a valid loopback HTTP URI");
    }
    String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
    if (!"http".equals(scheme) && !"https".equals(scheme)) {
      throw new IllegalArgumentException("RAG_ROUTER_ENDPOINT must use http or https");
    }
    if (uri.getRawUserInfo() != null) {
      throw new IllegalArgumentException("RAG_ROUTER_ENDPOINT must not include user info");
    }
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host);
    if (!loopback) {
      try {
        loopback = InetAddress.getByName(host).isLoopbackAddress();
      } catch (UnknownHostException ignored) {
        loopback = false;
      }
    }
    if (!loopback) {
      throw new IllegalArgumentException("RAG_ROUTER_ENDPOINT must target a loopback host (got " + host + ")");
    }
    return uri;
  }
}
