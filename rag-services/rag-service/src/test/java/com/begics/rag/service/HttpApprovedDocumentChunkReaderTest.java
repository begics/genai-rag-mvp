package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpApprovedDocumentChunkReaderTest {
  @Test
  void fetchesApprovedChunksUsingThePrivateJobAndWorkspaceReference() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    HttpApprovedDocumentChunkReader reader =
        new HttpApprovedDocumentChunkReader(builder, "http://file-service:8080", "test-token");
    server.expect(requestTo("http://file-service:8080/internal/indexing/jobs/" + jobId
            + "/approved-chunks?workspaceId=" + workspaceId))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "Bearer test-token"))
        .andRespond(withSuccess("""
            {"workspaceId":"%s","indexingJobId":"%s","chunks":[{"sequence":0,"content":"approved chunk"}]}
            """.formatted(workspaceId, jobId), MediaType.APPLICATION_JSON));

    var artifact = reader.readApprovedChunks(workspaceId, jobId);

    assertThat(artifact.workspaceId()).isEqualTo(workspaceId);
    assertThat(artifact.indexingJobId()).isEqualTo(jobId);
    assertThat(artifact.chunks()).hasSize(1);
    assertThat(artifact.chunks().getFirst().content()).isEqualTo("approved chunk");
    server.verify();
  }
}
