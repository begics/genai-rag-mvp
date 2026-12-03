package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class RagWorkflowModelClientTest {
  private MockRestServiceServer server;
  private RagWorkflowModelClient client;

  @BeforeEach
  void setUp() {
    RestClient.Builder builder = RestClient.builder();
    server = MockRestServiceServer.bindTo(builder).build();
    client = new RagWorkflowModelClient(builder, "http://rag-service:8080", "service-token");
  }

  @Test
  void embedsTextsThroughTheInternalEndpoint() {
    server.expect(requestTo("http://rag-service:8080/internal/workflow-models/embed"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer service-token"))
        .andExpect(content().json("{\"texts\":[\"a\",\"b\"]}"))
        .andRespond(withSuccess(
            "{\"modelId\":\"model-a\",\"vectors\":[[0.5,1.0],[1.5,2.0]]}", MediaType.APPLICATION_JSON));

    var response = client.embed(List.of("a", "b"));

    assertThat(response.modelId()).isEqualTo("model-a");
    assertThat(response.vectors()).hasSize(2);
    assertThat(response.vectors().get(1)).containsExactly(1.5f, 2.0f);
    server.verify();
  }

  @Test
  void readsTheCurrentEmbeddingModel() {
    server.expect(requestTo("http://rag-service:8080/internal/workflow-models/embed/model"))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer service-token"))
        .andRespond(withSuccess("{\"modelId\":\"model-a\"}", MediaType.APPLICATION_JSON));

    assertThat(client.embeddingModelId()).isEqualTo("model-a");
    server.verify();
  }
}
