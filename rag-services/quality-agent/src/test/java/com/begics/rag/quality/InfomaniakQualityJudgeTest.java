package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class InfomaniakQualityJudgeTest {
  private RestClient.Builder builder;
  private MockRestServiceServer server;
  private InfomaniakQualityJudge judge;

  @BeforeEach
  void setUp() {
    builder = RestClient.builder().baseUrl("http://judge.test");
    server = MockRestServiceServer.bindTo(builder).build();
    var properties = new QualityAgentProperties(
        false, "token", "http://localhost:8080", 60_000, 5_000, "judge-model", "api-key", "1");
    judge = new InfomaniakQualityJudge(properties, builder.build(), JsonMapper.builder().build());
  }

  @Test
  void sendsRedactedBoundedEvidenceAndParsesAssessment() {
    String sources = java.util.stream.IntStream.range(0, 7)
        .mapToObj(index -> "{\"documentId\":\"" + UUID.randomUUID()
            + "\",\"source\":\"source-" + index + "\",\"chunk\":" + index
            + (index == 1 ? ",\"pageNumber\":2" : "") + "}")
        .collect(java.util.stream.Collectors.joining(","));
    String diagnostic = """
        {"question":"Contact person@example.test",
         "context":"Evidence %s",
         "response":{"answer":"Answer person@example.test","sources":[%s]}}
        """.formatted("x".repeat(12_100), sources);
    server.expect(requestTo("http://judge.test/chat/completions"))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("[REDACTED_EMAIL]")))
        .andExpect(content().string(org.hamcrest.Matchers.not(
            org.hamcrest.Matchers.containsString("person@example.test"))))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("[TRUNCATED]")))
        .andExpect(content().string(org.hamcrest.Matchers.not(
            org.hamcrest.Matchers.containsString("source-5"))))
        .andRespond(withSuccess("""
            {"choices":[{"message":{"content":"{\\"relevance\\":4,\\"groundedness\\":3,\\"citation_support\\":2,\\"concern\\":\\"NONE\\"}"}}],
             "usage":{"prompt_tokens":42,"completion_tokens":8}}
            """, MediaType.APPLICATION_JSON));

    assertThat(judge.evaluate(diagnostic))
        .isEqualTo(new QualityAssessment(4, 3, 2, "NONE", 42, 8));
    server.verify();
  }

  @Test
  void rejectsMissingEvidenceAndEmptyProviderResponses() {
    assertThatThrownBy(() -> judge.evaluate("""
        {"question":"","response":{"answer":"answer"}}
        """)).isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("missing content");

    server.expect(requestTo("http://judge.test/chat/completions"))
        .andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> judge.evaluate("""
        {"question":"q","context":"e","response":{"answer":"a","sources":[]}}
        """)).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("empty response");
  }
}
