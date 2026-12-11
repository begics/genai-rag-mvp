package com.begics.rag.storage;

import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.DocumentParser;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Delegates Docling conversion of a stored object to extractor-service, so the original is not sent
 * from this process. Callers must scan the object for malware first and pass the ETag they scanned.
 */
@Component
public class ExtractorClient {
  static final int MAX_RESPONSE_BYTES = 40 * 1024 * 1024;
  private static final int MIN_TOKEN_LENGTH = 32;

  private final boolean configured;
  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  @Autowired
  public ExtractorClient(
      @Value("${app.extractor.base-url:}") String baseUrl,
      @Value("${app.extractor.api-token:}") String apiToken,
      @Value("${app.extractor.timeout-ms:320000}") int timeoutMillis,
      ObjectMapper objectMapper) {
    this(baseUrl, apiToken, objectMapper, RestClient.builder().requestFactory(requestFactory(timeoutMillis)));
  }

  ExtractorClient(String baseUrl, String apiToken, ObjectMapper objectMapper, RestClient.Builder builder) {
    String url = baseUrl == null ? "" : baseUrl.strip();
    String token = apiToken == null ? "" : apiToken.strip();
    this.configured = !url.isEmpty();
    this.objectMapper = objectMapper;
    if (!configured) {
      this.restClient = null;
      return;
    }
    validateBaseUrl(url);
    if (token.length() < MIN_TOKEN_LENGTH) {
      throw new IllegalStateException(
          "EXTRACTOR_API_TOKEN must be set to at least 32 characters when EXTRACTOR_BASE_URL is set");
    }
    this.restClient = builder.baseUrl(url).defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token).build();
  }

  public boolean configured() {
    return configured;
  }

  /** Returns the Markdown for the object and requires the extractor to persist a copy. */
  public String extract(String key, String etag) {
    return extractWithLayout(key, etag).markdown();
  }

  public DocumentParser.Result extractWithLayout(String key, String etag) {
    if (!configured) {
      throw new IllegalStateException("The extractor service is not configured");
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("key", key);
    body.put("store", true);
    if (etag != null && !etag.isBlank()) {
      body.put("etag", etag);
    }
    try {
      return restClient.post()
          .uri("/api/extractions")
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .body(body)
          .exchange((request, response) -> {
            HttpStatusCode status = response.getStatusCode();
            if (!status.is2xxSuccessful()) {
              throw failure(status, response.getBody().readNBytes(8 * 1024));
            }
            byte[] responseBody = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (responseBody.length > MAX_RESPONSE_BYTES) {
              throw new ResponseStatusException(
                  HttpStatus.BAD_GATEWAY, "Extractor response exceeded the size limit");
            }
            JsonNode result = objectMapper.readTree(responseBody);
            JsonNode markdown = result.path("markdown");
            if (!markdown.isTextual()) {
              throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Extractor returned an invalid response");
            }
            JsonNode outputKey = result.path("outputKey");
            String expectedOutputKey = "extracted/" + key + ".md";
            if (!outputKey.isTextual() || !expectedOutputKey.equals(outputKey.asText())) {
              throw new ResponseStatusException(
                  HttpStatus.BAD_GATEWAY, "Extractor did not persist Markdown at the expected object key");
            }
            JsonNode layout = result.path("layout");
            DocumentLayout parsedLayout = layout.isMissingNode() || layout.isNull()
                ? null : objectMapper.treeToValue(layout, DocumentLayout.class);
            if (parsedLayout != null && parsedLayout.pageTextHash() != null
                && (!DocumentLayout.textHash(markdown.asText()).equals(parsedLayout.pageTextHash())
                    || parsedLayout.pageSpans().stream().anyMatch(span -> span.end() > markdown.asText().length()))) {
              throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Extractor returned invalid page provenance");
            }
            return new DocumentParser.Result(markdown.asText(), parsedLayout);
          });
    } catch (ResponseStatusException exception) {
      throw exception;
    } catch (JacksonException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Extractor returned an invalid response", exception);
    } catch (RestClientException exception) {
      throw new ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE, "Extractor service is unavailable", exception);
    }
  }

  /** Keeps the status so the indexing worker retries 429/5xx and fails permanently on other errors. */
  private ResponseStatusException failure(HttpStatusCode status, byte[] errorBody) {
    int code = status.value();
    if (code == 401 || code == 403) {
      return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Extractor rejected the service token");
    }
    String detail = "";
    try {
      detail = objectMapper.readTree(errorBody).path("detail").asText("");
    } catch (JacksonException ignored) {
      // The status alone is reported.
    }
    if (detail.length() > 300) {
      detail = detail.substring(0, 300);
    }
    return new ResponseStatusException(
        status, detail.isBlank() ? "Extractor returned HTTP " + code : "Extractor: " + detail);
  }

  private static JdkClientHttpRequestFactory requestFactory(int timeoutMillis) {
    if (timeoutMillis < 1_000 || timeoutMillis > 600_000) {
      throw new IllegalArgumentException("Extractor timeout must be between 1000 and 600000 milliseconds");
    }
    var httpClient = java.net.http.HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .version(java.net.http.HttpClient.Version.HTTP_1_1)
        .build();
    var factory = new JdkClientHttpRequestFactory(httpClient);
    factory.setReadTimeout(Duration.ofMillis(timeoutMillis));
    return factory;
  }

  private static void validateBaseUrl(String baseUrl) {
    try {
      URI uri = URI.create(baseUrl);
      if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
          || uri.getHost() == null || uri.getUserInfo() != null
          || uri.getQuery() != null || uri.getFragment() != null) {
        throw new IllegalArgumentException();
      }
    } catch (IllegalArgumentException exception) {
      throw new IllegalStateException(
          "EXTRACTOR_BASE_URL must be an HTTP(S) URL without credentials or query parameters", exception);
    }
  }
}
