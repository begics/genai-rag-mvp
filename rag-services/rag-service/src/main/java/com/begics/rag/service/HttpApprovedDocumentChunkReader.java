package com.begics.rag.service;

import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.http.InternalRestClients;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HttpApprovedDocumentChunkReader implements ApprovedDocumentChunkReader {
  private final RestClient client;
  private final String serviceToken;

  @Autowired
  public HttpApprovedDocumentChunkReader(
      RestClient.Builder builder,
      @Value("${app.file.internal-url:http://file-service:8080}") String fileInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken,
      @Value("${app.internal-client.connect-timeout-ms:3000}") long connectTimeoutMs,
      @Value("${app.internal-client.fast-read-timeout-ms:30000}") long readTimeoutMs) {
    this(InternalRestClients.cloneBuilder(
        builder, Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs)),
        fileInternalUrl, serviceToken);
  }

  public HttpApprovedDocumentChunkReader(
      RestClient.Builder builder,
      String fileInternalUrl,
      String serviceToken) {
    this.client = builder.clone().baseUrl(fileInternalUrl).build();
    this.serviceToken = serviceToken;
  }

  @Override
  public IndexingChunkArtifact readApprovedChunks(UUID workspaceId, UUID indexingJobId) {
    if (serviceToken.isBlank()) {
      throw new IllegalStateException("RAG_INTERNAL_SERVICE_TOKEN is required to fetch approved document chunks");
    }
    IndexingChunkArtifact artifact = client.get()
        .uri(uri -> uri.path("/internal/indexing/jobs/{jobId}/approved-chunks")
            .queryParam("workspaceId", workspaceId)
            .build(indexingJobId))
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
        .retrieve()
        .body(IndexingChunkArtifact.class);
    if (artifact == null || !workspaceId.equals(artifact.workspaceId())
        || !indexingJobId.equals(artifact.indexingJobId())
        || artifact.chunks() == null || artifact.chunks().isEmpty()) {
      throw new IllegalStateException("File service returned invalid approved document chunks");
    }
    return artifact;
  }
}
