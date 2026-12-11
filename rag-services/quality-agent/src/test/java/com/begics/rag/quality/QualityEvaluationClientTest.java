package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class QualityEvaluationClientTest {
  @Test
  void claimsAndReportsEvaluationsUsingThePrivateToken() {
    UUID diagnosticId = UUID.randomUUID();
    QualityAgentProperties properties = new QualityAgentProperties(
        true, "private-shared-token", "http://rag-service:8080", 60000, 60000,
        "judge-model", "provider-key", "1234");
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://rag-service:8080/internal/quality-evaluations/claim"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Quality-Agent-Token", "private-shared-token"))
        .andRespond(withSuccess("""
            [{"diagnosticId":"%s","detail":"{}"}]
            """.formatted(diagnosticId), MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://rag-service:8080/internal/quality-evaluations/" + diagnosticId + "/complete"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Quality-Agent-Token", "private-shared-token"))
        .andExpect(jsonPath("$.relevance").value(4))
        .andExpect(jsonPath("$.model").value("judge-model"))
        .andRespond(withSuccess());
    server.expect(requestTo("http://rag-service:8080/internal/quality-evaluations/" + diagnosticId + "/fail"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Quality-Agent-Token", "private-shared-token"))
        .andRespond(withSuccess());

    QualityEvaluationClient client = new QualityEvaluationClient(properties, builder);
    var item = client.claimBatch().getFirst();
    assertThat(item.diagnosticId()).isEqualTo(diagnosticId);
    assertThat(item.detail()).isEqualTo("{}");
    client.complete(item, new QualityAssessment(4, 3, 2, "NONE", 120, 25));
    client.fail(item);

    server.verify();
  }
}