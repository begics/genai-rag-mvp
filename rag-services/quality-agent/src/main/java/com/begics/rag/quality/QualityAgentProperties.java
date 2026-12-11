package com.begics.rag.quality;

import java.net.URI;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "rag.quality-agent")
public record QualityAgentProperties(
    boolean enabled,
    String internalToken,
    String ragApiBaseUrl,
    int pollIntervalMs,
    int requestTimeoutMs,
    String model,
    String apiKey,
    String productId) {

  public QualityAgentProperties {
    internalToken = internalToken == null ? "" : internalToken.strip();
    ragApiBaseUrl = ragApiBaseUrl == null ? "" : ragApiBaseUrl.strip();
    model = model == null ? "" : model.strip();
    apiKey = apiKey == null ? "" : apiKey.strip();
    productId = productId == null ? "" : productId.strip();
    if (pollIntervalMs < 5000 || pollIntervalMs > 3_600_000) {
      throw new IllegalArgumentException("RAG_QUALITY_AGENT_POLL_INTERVAL_MS must be between 5000 and 3600000");
    }
    if (requestTimeoutMs < 1000 || requestTimeoutMs > 120_000) {
      throw new IllegalArgumentException("INFOMANIAK_AI_REQUEST_TIMEOUT_MS must be between 1000 and 120000");
    }
    if (enabled) {
      if (internalToken.isBlank()) {
        throw new IllegalArgumentException("RAG_QUALITY_AGENT_INTERNAL_TOKEN must be configured when quality evaluation is enabled");
      }
      if (apiKey.isBlank() || model.isBlank()) {
        throw new IllegalArgumentException("Infomaniak API key and judge model are required when quality evaluation is enabled");
      }
      try {
        if (Integer.parseInt(productId) < 1) {
          throw new IllegalArgumentException("INFOMANIAK_AI_PRODUCT_ID must be a positive integer");
        }
      } catch (NumberFormatException exception) {
        throw new IllegalArgumentException("INFOMANIAK_AI_PRODUCT_ID must be a positive integer", exception);
      }
      URI baseUri = URI.create(ragApiBaseUrl);
      if (!List.of("http", "https").contains(baseUri.getScheme())
          || !List.of("rag-service", "localhost", "127.0.0.1").contains(baseUri.getHost())
          || baseUri.getUserInfo() != null || baseUri.getQuery() != null || baseUri.getFragment() != null) {
        throw new IllegalArgumentException("RAG_QUALITY_AGENT_RAG_API_BASE_URL must be an HTTP(S) URL");
      }
    }
  }
}