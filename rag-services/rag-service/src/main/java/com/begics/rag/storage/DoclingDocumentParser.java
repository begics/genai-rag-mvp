package com.begics.rag.storage;

import com.begics.rag.domain.DocumentParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.JacksonException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class DoclingDocumentParser implements DocumentParser {
  static final int MAX_RESPONSE_BYTES = 40 * 1024 * 1024;
  static final int MAX_EXTRACTED_CHARACTERS = 5_000_000;
  private final String baseUrl;
  private final RestClient restClient;
  private final RestClient healthClient;
  private final ObjectMapper objectMapper;

  @org.springframework.beans.factory.annotation.Autowired
  public DoclingDocumentParser(
      @Value("${app.docling.base-url:}") String configuredBaseUrl,
      @Value("${app.docling.timeout-ms:310000}") int timeoutMillis,
      ObjectMapper objectMapper) {
    if (timeoutMillis < 1_000 || timeoutMillis > 600_000) {
      throw new IllegalArgumentException("Docling timeout must be between 1000 and 600000 milliseconds");
    }
    this.baseUrl = validateBaseUrl(configuredBaseUrl);
    this.objectMapper = objectMapper;

    var httpClient = java.net.http.HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .version(java.net.http.HttpClient.Version.HTTP_1_1)
        .build();
    var requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(Duration.ofMillis(timeoutMillis));
    RestClient.Builder clientBuilder = RestClient.builder().requestFactory(requestFactory);
    if (!baseUrl.isBlank()) {
      clientBuilder.baseUrl(baseUrl);
    }
    this.restClient = clientBuilder.build();

    var healthRequestFactory = new JdkClientHttpRequestFactory(
        java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
    healthRequestFactory.setReadTimeout(Duration.ofSeconds(2));
    RestClient.Builder healthClientBuilder = RestClient.builder().requestFactory(healthRequestFactory);
    if (!baseUrl.isBlank()) {
      healthClientBuilder.baseUrl(baseUrl);
    }
    this.healthClient = healthClientBuilder.build();
  }

  DoclingDocumentParser(String configuredBaseUrl, RestClient restClient, ObjectMapper objectMapper) {
    this.baseUrl = validateBaseUrl(configuredBaseUrl);
    this.restClient = restClient;
    this.healthClient = restClient;
    this.objectMapper = objectMapper;
  }

  @Override
  public boolean available() {
    if (baseUrl.isBlank()) {
      return false;
    }
    try {
      healthClient.get().uri("/health").retrieve().toBodilessEntity();
      return true;
    } catch (RestClientException exception) {
      return false;
    }
  }

  @Override
  public String extract(String filename, String mediaType, byte[] content) {
    if (!available()) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Docling conversion service is unavailable");
    }
    if (filename == null || !filename.matches("[A-Za-z0-9._ -]{1,255}")
        || content == null || content.length == 0) {
      throw new IllegalArgumentException("Docling requires a filename and non-empty document content");
    }

    ByteArrayResource file = new ByteArrayResource(content) {
      @Override
      public String getFilename() {
        return filename;
      }
    };
    HttpHeaders fileHeaders = new HttpHeaders();
    fileHeaders.setContentType(MediaType.parseMediaType(mediaType));
    MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
    form.add("files", new HttpEntity<>(file, fileHeaders));
    form.add("to_formats", "md");
    form.add("do_ocr", "true");
    form.add("table_mode", "accurate");

    try {
      return restClient.post()
          .uri("/v1/convert/file")
          .contentType(MediaType.MULTIPART_FORM_DATA)
          .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
          .body(form)
          .exchange((request, response) -> {
            if (!response.getStatusCode().is2xxSuccessful()) {
              byte[] errorBody = response.getBody().readNBytes(8 * 1024);
              throw new ResponseStatusException(
                  HttpStatus.BAD_GATEWAY,
                  "Docling conversion service returned HTTP " + response.getStatusCode().value()
                      + ": " + validationSummary(errorBody));
            }
            byte[] responseBody = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (responseBody.length > MAX_RESPONSE_BYTES) {
              throw new ResponseStatusException(
                  HttpStatus.BAD_GATEWAY, "Docling conversion response exceeded the size limit");
            }
            return extractMarkdown(responseBody);
          });
    } catch (ResponseStatusException exception) {
      throw exception;
    } catch (JacksonException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Docling returned an invalid response", exception);
    } catch (RestClientException exception) {
      throw new ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE, "Docling conversion service could not be reached", exception);
    }
  }

  private String validationSummary(byte[] responseBody) {
    try {
      JsonNode detail = objectMapper.readTree(responseBody).path("detail");
      List<String> errors = new ArrayList<>();
      if (detail.isArray()) {
        for (JsonNode error : detail) {
          String type = error.path("type").asText("");
          JsonNode location = error.path("loc");
          if (!type.matches("[a-z0-9_]{1,64}") || !location.isArray()) {
            continue;
          }
          List<String> parts = new ArrayList<>();
          for (JsonNode part : location) {
            if (part.isTextual() && part.asText().matches("[A-Za-z0-9_]{1,64}")) {
              parts.add(part.asText());
            } else if (part.isIntegralNumber()) {
              parts.add(part.asText());
            }
          }
          errors.add(String.join(".", parts) + " (" + type + ")");
        }
      }
      if (!errors.isEmpty()) {
        return "request validation failed at " + String.join(", ", errors);
      }
    } catch (JacksonException ignored) {
      // Do not expose an unstructured upstream error body.
    }
    return "conversion service rejected the document";
  }

  private String extractMarkdown(byte[] responseBody) {
    JsonNode root = objectMapper.readTree(responseBody);
    if (root == null || !"success".equalsIgnoreCase(root.path("status").asText())) {
      throw new ResponseStatusException(
          HttpStatus.UNPROCESSABLE_ENTITY, "Docling could not convert the uploaded document");
    }
    String markdown = root.path("document").path("md_content").asText("");
    if (markdown.isBlank()) {
      throw new ResponseStatusException(
          HttpStatus.UNPROCESSABLE_ENTITY, "Docling returned no readable document text");
    }
    if (markdown.length() > MAX_EXTRACTED_CHARACTERS) {
      throw new ResponseStatusException(
          HttpStatus.PAYLOAD_TOO_LARGE, "Document exceeds the 5,000,000 character extraction limit");
    }
    return markdown.strip();
  }

  private static String validateBaseUrl(String configuredBaseUrl) {
    if (configuredBaseUrl == null || configuredBaseUrl.isBlank()) {
      return "";
    }
    String normalized = configuredBaseUrl.strip().replaceAll("/+$", "");
    URI uri;
    try {
      uri = URI.create(normalized);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException("Docling base URL must be a valid HTTP(S) URL", exception);
    }
    if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
        || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
      throw new IllegalArgumentException("Docling base URL must be a valid HTTP(S) URL without credentials or query");
    }
    return normalized;
  }

  static String mediaTypeFor(String filename, boolean pdfSignature) {
    String lower = filename.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".pdf") || pdfSignature) {
      return "application/pdf";
    }
    if (lower.endsWith(".png")) {
      return "image/png";
    }
    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
      return "image/jpeg";
    }
    if (lower.endsWith(".docx")) {
      return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    }
    if (lower.endsWith(".pptx")) {
      return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    }
    if (lower.endsWith(".xlsx")) {
      return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    }
    throw new IllegalArgumentException("Unsupported Docling document format");
  }
}
