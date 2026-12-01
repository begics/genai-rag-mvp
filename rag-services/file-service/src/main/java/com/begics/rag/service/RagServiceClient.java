package com.begics.rag.service;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.http.InternalRestClients;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class RagServiceClient implements IndexingTarget, FileWorkflowDocumentAccess {
  private final RestClient client;
  private final String authorization;

  @Autowired
  public RagServiceClient(
      RestClient.Builder builder,
      @Value("${app.rag.internal-url:http://rag-service:8080}") String ragInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken,
      @Value("${app.internal-client.connect-timeout-ms:3000}") long connectTimeoutMs,
      @Value("${app.internal-client.query-read-timeout-ms:600000}") long readTimeoutMs) {
    this(InternalRestClients.cloneBuilder(
        builder, Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs)),
        ragInternalUrl, serviceToken);
  }

  public RagServiceClient(
      RestClient.Builder builder,
      String ragInternalUrl,
      String serviceToken) {
    if (serviceToken.isBlank()) {
      throw new IllegalStateException("RAG_INTERNAL_SERVICE_TOKEN is required for file-service access");
    }
    this.client = builder.clone().baseUrl(ragInternalUrl).build();
    this.authorization = "Bearer " + serviceToken;
  }

  @Override
  public IndexingResult indexDocument(IndexDocumentRequest request) {
    return post("/internal/indexing/document", request, IndexingResult.class);
  }

  @Override
  public ReindexResult reindexMissingEmbeddings(ReindexRequest request) {
    return post("/internal/indexing/reindex", request, ReindexResult.class);
  }

  @Override
  public List<IndexedDocument> listDocuments(UUID workspaceId) {
    List<IndexedDocument> response = client.get()
        .uri("/internal/documents/workspaces/{workspaceId}", workspaceId)
        .header(HttpHeaders.AUTHORIZATION, authorization)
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
        .header(HttpHeaders.AUTHORIZATION, authorization)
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
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .retrieve()
        .toBodilessEntity();
  }

  @Override
  public long indexedUsage(String ownerSubject) {
    Long response = client.get()
        .uri(uri -> uri.path("/internal/documents/owners/{subject}/indexed-usage").build(ownerSubject))
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .retrieve()
        .body(Long.class);
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty indexed usage response");
    }
    return response;
  }

  private <T> T post(String path, Object body, Class<T> responseType) {
    T response = client.post()
        .uri(path)
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .body(body)
        .retrieve()
        .body(responseType);
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty response for " + path);
    }
    return response;
  }
}
