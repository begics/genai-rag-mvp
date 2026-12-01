package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpFileWorkflowDocumentAccessTest {
  private static final String SERVICE_TOKEN = "private-test-service-token";

  @Test
  void delegatesDocumentAccessToThePrivateRagApi() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    HttpFileWorkflowDocumentAccess access =
        new HttpFileWorkflowDocumentAccess(builder, "http://rag-service:8080", SERVICE_TOKEN);
    UUID workspaceId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();

    server.expect(requestTo("http://rag-service:8080/internal/documents/workspaces/" + workspaceId))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "Bearer " + SERVICE_TOKEN))
        .andRespond(withSuccess("""
            [{"id":"doc-1","source":"uploads/file.txt","chunks":2,"indexedBytes":128}]
            """, MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://rag-service:8080/internal/documents/workspaces/" + workspaceId + "/"
        + documentId + "/chunks/1"))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "Bearer " + SERVICE_TOKEN))
        .andRespond(withSuccess("""
            {"source":"uploads/file.txt","content":"indexed text"}
            """, MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://rag-service:8080/internal/documents/workspaces/" + workspaceId
        + "/source?source=uploads/file.txt"))
        .andExpect(method(HttpMethod.DELETE))
        .andExpect(header("Authorization", "Bearer " + SERVICE_TOKEN))
        .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent());
    server.expect(requestTo("http://rag-service:8080/internal/documents/owners/owner-subject/indexed-usage"))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "Bearer " + SERVICE_TOKEN))
        .andRespond(withSuccess("256", MediaType.APPLICATION_JSON));

    assertThat(access.listDocuments(workspaceId)).containsExactly(
        new FileWorkflowDocumentAccess.IndexedDocument("doc-1", "uploads/file.txt", 2, 128));
    assertThat(access.sourceChunk(workspaceId, documentId, 1))
        .contains(new FileWorkflowDocumentAccess.SourceChunk("uploads/file.txt", "indexed text"));
    access.deleteBySource(workspaceId, "uploads/file.txt");
    assertThat(access.indexedUsage("owner-subject")).isEqualTo(256);
    server.verify();
  }

  @Test
  void refusesRemoteConfigurationWithoutAServiceToken() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> new HttpFileWorkflowDocumentAccess(RestClient.builder(), "http://rag-service:8080", " "))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("RAG_INTERNAL_SERVICE_TOKEN");
  }
}
