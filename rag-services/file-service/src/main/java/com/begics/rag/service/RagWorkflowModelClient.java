package com.begics.rag.service;

import com.begics.rag.contract.FileWorkflowModelApi;
import com.begics.rag.domain.InvoiceExtraction;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.domain.TranscriptionFormats;
import com.begics.rag.http.InternalRestClients;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.InvoiceExtractor;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class RagWorkflowModelClient implements DocumentRiskScreening, SpeechTranscription, InvoiceExtractor {
  private final RestClient client;
  private final String authorization;

  @Autowired
  public RagWorkflowModelClient(
      RestClient.Builder builder,
      @Value("${app.rag.internal-url:http://rag-service:8080}") String ragInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken,
      @Value("${app.internal-client.connect-timeout-ms:3000}") long connectTimeoutMs,
      @Value("${app.internal-client.query-read-timeout-ms:600000}") long readTimeoutMs) {
    this(InternalRestClients.cloneBuilder(
        builder, Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs)),
        ragInternalUrl, serviceToken);
  }

  public RagWorkflowModelClient(
      RestClient.Builder builder,
      String ragInternalUrl,
      String serviceToken) {
    if (serviceToken.isBlank()) {
      throw new IllegalStateException("RAG_INTERNAL_SERVICE_TOKEN is required for workflow model access");
    }
    this.client = builder.clone().baseUrl(ragInternalUrl).build();
    this.authorization = "Bearer " + serviceToken;
  }

  @Override
  public ScreeningResult evaluate(String text) {
    return requireBody(client.post()
        .uri("/internal/workflow-models/screen")
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new FileWorkflowModelApi.TextRequest(text))
        .retrieve()
        .body(ScreeningResult.class), "screening");
  }

  @Override
  public boolean available() {
    FileWorkflowModelApi.AvailabilityResponse response = requireBody(client.get()
        .uri("/internal/workflow-models/transcription/available")
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .retrieve()
        .body(FileWorkflowModelApi.AvailabilityResponse.class), "transcription availability");
    return response.available();
  }

  @Override
  public boolean supports(String filename) {
    return TranscriptionFormats.supports(filename);
  }

  @Override
  public String transcribe(String filename, byte[] content) {
    return requireBody(client.post()
        .uri(uri -> uri.path("/internal/workflow-models/transcription")
            .queryParam("filename", filename).build())
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(content)
        .retrieve()
        .body(String.class), "transcription");
  }

  @Override
  public InvoiceExtraction extract(String text) {
    return requireBody(client.post()
        .uri("/internal/workflow-models/invoice")
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new FileWorkflowModelApi.TextRequest(text))
        .retrieve()
        .body(InvoiceExtraction.class), "invoice extraction");
  }

  public FileWorkflowModelApi.EmbedResponse embed(java.util.List<String> texts) {
    return requireBody(client.post()
        .uri("/internal/workflow-models/embed")
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new FileWorkflowModelApi.EmbedRequest(texts))
        .retrieve()
        .body(FileWorkflowModelApi.EmbedResponse.class), "embedding");
  }

  public String embeddingModelId() {
    return requireBody(client.get()
        .uri("/internal/workflow-models/embed/model")
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .retrieve()
        .body(FileWorkflowModelApi.EmbeddingModelResponse.class), "embedding model").modelId();
  }

  private static <T> T requireBody(T body, String operation) {
    if (body == null) {
      throw new IllegalStateException("RAG service returned an empty " + operation + " response");
    }
    return body;
  }
}
