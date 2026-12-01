package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.FileWorkflowDocumentComparison;
import com.begics.rag.http.InternalRestClients;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HttpFileWorkflowDocumentComparison implements FileWorkflowDocumentComparison {
  private final RestClient client;
  private final String authorization;

  @Autowired
  public HttpFileWorkflowDocumentComparison(
      RestClient.Builder builder,
      @Value("${app.file.internal-url:http://file-service:8080}") String fileInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken,
      @Value("${app.internal-client.connect-timeout-ms:3000}") long connectTimeoutMs,
      @Value("${app.internal-client.fast-read-timeout-ms:30000}") long readTimeoutMs) {
    this(InternalRestClients.cloneBuilder(
        builder, Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs)),
        fileInternalUrl, serviceToken);
  }

  public HttpFileWorkflowDocumentComparison(
      RestClient.Builder builder,
      String fileInternalUrl,
      String serviceToken) {
    this.client = builder.clone().baseUrl(fileInternalUrl).build();
    this.authorization = "Bearer " + serviceToken;
  }

  @Override
  public ApiModels.DocumentCompareResponse compare(ApiModels.DocumentCompareRequest request, UUID workspaceId) {
    ApiModels.DocumentCompareResponse response = client.post()
        .uri("/internal/documents/compare")
        .header(HttpHeaders.AUTHORIZATION, authorization)
        .body(new CompareRequest(request, workspaceId))
        .retrieve()
        .body(ApiModels.DocumentCompareResponse.class);
    if (response == null) {
      throw new IllegalStateException("File service returned an empty document comparison response");
    }
    return response;
  }

  private record CompareRequest(ApiModels.DocumentCompareRequest request, UUID workspaceId) {}
}
