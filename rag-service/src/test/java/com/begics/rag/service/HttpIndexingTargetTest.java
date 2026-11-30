package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.begics.rag.contract.IndexingTarget;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpIndexingTargetTest {
  private static final String SERVICE_TOKEN = "private-test-service-token";

  @Test
  void sendsIndexingRequestsToThePrivateRagApiWithServiceAuthentication() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    HttpIndexingTarget target = new HttpIndexingTarget(builder, "http://rag-service:8080", SERVICE_TOKEN);
    UUID workspaceId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    server.expect(requestTo("http://rag-service:8080/internal/indexing/chunks"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer " + SERVICE_TOKEN))
        .andExpect(content().json("""
            {"source":"uploads/file.txt","chunks":["approved text"],"workspaceId":"%s","documentId":"%s"}
            """.formatted(workspaceId, documentId)))
        .andRespond(withSuccess("""
            {"documentId":"indexed-document","chunks":3}
            """, MediaType.APPLICATION_JSON));

    IndexingTarget.IndexingResult result = target.indexChunks(new IndexingTarget.IndexChunksRequest(
        "uploads/file.txt", List.of("approved text"), workspaceId, documentId));

    assertThat(result).isEqualTo(new IndexingTarget.IndexingResult("indexed-document", 3));
    server.verify();
  }

  @Test
  void sendsReembeddingRequestsAndReturnsTheCompletedCount() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    HttpIndexingTarget target = new HttpIndexingTarget(builder, "http://rag-service:8080", SERVICE_TOKEN);
    UUID workspaceId = UUID.randomUUID();
    server.expect(requestTo("http://rag-service:8080/internal/indexing/reindex"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer " + SERVICE_TOKEN))
        .andExpect(content().json("""
            {"workspaceId":"%s"}
            """.formatted(workspaceId)))
        .andRespond(withSuccess("{\"chunksEmbedded\":17}", MediaType.APPLICATION_JSON));

    IndexingTarget.ReindexResult result = target.reindexMissingEmbeddings(
        new IndexingTarget.ReindexRequest(workspaceId));

    assertThat(result).isEqualTo(new IndexingTarget.ReindexResult(17));
    server.verify();
  }

  @Test
  void refusesRemoteConfigurationWithoutAServiceToken() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> new HttpIndexingTarget(RestClient.builder(), "http://rag-service:8080", " "))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("RAG_INTERNAL_SERVICE_TOKEN");
  }
}
