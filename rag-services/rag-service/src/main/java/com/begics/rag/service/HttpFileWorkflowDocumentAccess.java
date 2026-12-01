package com.begics.rag.service;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.http.InternalRestClients;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
@Primary
@ConditionalOnProperty(name = "app.document-access", havingValue = "remote")
public class HttpFileWorkflowDocumentAccess implements FileWorkflowDocumentAccess {
  private final RestClient client;
  private final String serviceToken;

  @Autowired
  public HttpFileWorkflowDocumentAccess(
      RestClient.Builder builder,
      @Value("${app.rag.internal-url:http://rag-service:8080}") String ragInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken,
      @Value("${app.internal-client.connect-timeout-ms:3000}") long connectTimeoutMs,
      @Value("${app.internal-client.fast-read-timeout-ms:30000}") long readTimeoutMs) {
    this(InternalRestClients.cloneBuilder(
        builder, Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs)),
        ragInternalUrl, serviceToken);
  }

  public HttpFileWorkflowDocumentAccess(
      RestClient.Builder builder,
      String ragInternalUrl,
      String serviceToken) {
    if (serviceToken.isBlank()) {
      throw new IllegalStateException("RAG_INTERNAL_SERVICE_TOKEN is required for remote document access");
    }
    this.client = builder.clone().baseUrl(ragInternalUrl).build();
    this.serviceToken = serviceToken;
  }

  @Override
  public List<IndexedDocument> listDocuments(UUID workspaceId) {
    List<IndexedDocument> response = client.get()
        .uri("/internal/documents/workspaces/{workspaceId}", workspaceId)
        .header(HttpHeaders.AUTHORIZATION, authorization())
        .retrieve()
        .body(new ParameterizedTypeReference<>() {});
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty document list");
    }
    return response;
  }

  @Override
  public Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber) {
    SourceChunk response = client.get()
        .uri("/internal/documents/workspaces/{workspaceId}/{documentId}/chunks/{chunkNumber}",
            workspaceId, documentId, chunkNumber)
        .header(HttpHeaders.AUTHORIZATION, authorization())
        .retrieve()
        .onStatus(status -> status.value() == 404, (request, result) -> {})
        .body(SourceChunk.class);
    return Optional.ofNullable(response);
  }

  @Override
  public void deleteBySource(UUID workspaceId, String source) {
    client.delete()
        .uri(uri -> uri.path("/internal/documents/workspaces/{workspaceId}/source")
            .queryParam("source", source).build(workspaceId))
        .header(HttpHeaders.AUTHORIZATION, authorization())
        .retrieve()
        .toBodilessEntity();
  }

  @Override
  public long indexedUsage(String ownerSubject) {
    Long response = client.get()
        .uri(uri -> uri.path("/internal/documents/owners/{subject}/indexed-usage")
            .build(ownerSubject))
        .header(HttpHeaders.AUTHORIZATION, authorization())
        .retrieve()
        .body(Long.class);
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty indexed usage response");
    }
    return response;
  }

  private String authorization() {
    return "Bearer " + serviceToken;
  }
}
