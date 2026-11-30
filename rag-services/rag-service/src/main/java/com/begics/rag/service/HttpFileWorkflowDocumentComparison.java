package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.FileWorkflowDocumentComparison;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HttpFileWorkflowDocumentComparison implements FileWorkflowDocumentComparison {
  private final RestClient client;
  private final String authorization;

  public HttpFileWorkflowDocumentComparison(
      RestClient.Builder builder,
      @Value("${app.file.internal-url:http://file-service:8080}") String fileInternalUrl,
      @Value("${app.internal-service.token:}") String serviceToken) {
    this.client = builder.baseUrl(fileInternalUrl).build();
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
