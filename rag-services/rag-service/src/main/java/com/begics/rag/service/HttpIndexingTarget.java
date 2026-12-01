package com.begics.rag.service;

import com.begics.rag.contract.IndexingTarget;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
@Primary
@ConditionalOnProperty(name = "app.indexing-target", havingValue = "remote")
public class HttpIndexingTarget implements IndexingTarget {
  private final RestClient client;
  private final String serviceToken;

  public HttpIndexingTarget(
      RestClient.Builder builder,
      @Value("${app.rag.internal-url:http://rag-service:8080}") String ragInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken) {
    if (serviceToken.isBlank()) {
      throw new IllegalStateException("RAG_INTERNAL_SERVICE_TOKEN is required for remote indexing");
    }
    this.client = builder.baseUrl(ragInternalUrl).build();
    this.serviceToken = serviceToken;
  }

  @Override
  public IndexingResult indexDocument(IndexDocumentRequest request) {
    return post("/internal/indexing/document", request, IndexingResult.class);
  }

  @Override
  public ReindexResult reindexMissingEmbeddings(ReindexRequest request) {
    return post("/internal/indexing/reindex", request, ReindexResult.class);
  }

  private <T> T post(String path, Object request, Class<T> responseType) {
    T response = client.post()
        .uri(path)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
        .body(request)
        .retrieve()
        .body(responseType);
    if (response == null) {
      throw new IllegalStateException("RAG service returned an empty indexing response");
    }
    return response;
  }
}
