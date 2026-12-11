package com.begics.rag.quality;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Component
class HttpRagasEvaluationClient implements RagasEvaluationClient {
  private final RestClient.Builder restClient;
  private final String baseUrl;
  private final String token;

  @Autowired
  HttpRagasEvaluationClient(
      RestClient.Builder restClient,
      @Value("${app.ragas.base-url:}") String baseUrl,
      @Value("${app.ragas.api-token:}") String token) {
    this.restClient = restClient;
    this.baseUrl = normalizeBaseUrl(baseUrl);
    this.token = token == null ? "" : token.strip();
  }

  @Override
  public JsonNode start(UUID workspaceId, String dataset, List<JsonNode> records) {
    return exchange(() -> client().post()
        .uri("/api/jobs")
        .body(Map.of("workspaceId", workspaceId.toString(), "dataset", dataset, "records", records))
        .retrieve()
        .body(JsonNode.class));
  }

  @Override
  public JsonNode list(UUID workspaceId) {
    return exchange(() -> client().get()
        .uri("/api/jobs?workspaceId={workspaceId}", workspaceId)
        .retrieve()
        .body(JsonNode.class));
  }

  @Override
  public JsonNode get(UUID workspaceId, UUID jobId) {
    return exchange(() -> client().get()
        .uri("/api/jobs/{jobId}?workspaceId={workspaceId}", jobId, workspaceId)
        .retrieve()
        .body(JsonNode.class));
  }

  private RestClient client() {
    if (baseUrl.isEmpty() || token.length() < 32) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "RAGAS evaluation service is not configured");
    }
    return restClient.clone().baseUrl(baseUrl)
        .defaultHeader("X-Ragas-Service-Token", token)
        .build();
  }

  private static JsonNode exchange(Supplier<JsonNode> operation) {
    try {
      JsonNode response = operation.get();
      if (response == null) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
            "RAGAS evaluation service returned an empty response");
      }
      return response;
    } catch (ResponseStatusException exception) {
      throw exception;
    } catch (RestClientResponseException exception) {
      HttpStatus status = HttpStatus.resolve(exception.getStatusCode().value());
      throw new ResponseStatusException(
          status == null ? HttpStatus.BAD_GATEWAY : status,
          "RAGAS evaluation service rejected the evaluation", exception);
    } catch (RestClientException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "RAGAS evaluation service request failed", exception);
    }
  }

  private static String normalizeBaseUrl(String value) {
    if (value == null || value.isBlank()) return "";
    try {
      URI uri = URI.create(value.strip());
      if (!uri.isAbsolute() || uri.getHost() == null
          || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
          || !List.of("http", "https").contains(uri.getScheme())) {
        throw new IllegalArgumentException();
      }
      return uri.toString().replaceAll("/+$", "");
    } catch (IllegalArgumentException exception) {
      throw new IllegalStateException("RAGAS_BASE_URL must be an HTTP(S) base URL", exception);
    }
  }

  @FunctionalInterface
  private interface Supplier<T> {
    T get();
  }
}
