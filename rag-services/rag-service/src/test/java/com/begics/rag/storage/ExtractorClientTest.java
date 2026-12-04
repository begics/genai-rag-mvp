package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class ExtractorClientTest {
  private static final String TOKEN = "0123456789abcdef0123456789abcdef";
  private static final String URL = "http://extractor:8080/api/extractions";

  private RestClient.Builder builder;
  private MockRestServiceServer server;

  @BeforeEach
  void setUp() {
    builder = RestClient.builder();
    server = MockRestServiceServer.bindTo(builder).build();
  }

  @Test
  void isOffWithoutABaseUrl() {
    ExtractorClient client = new ExtractorClient(" ", "", JsonMapper.builder().build(), builder);

    assertThat(client.configured()).isFalse();
    assertThatThrownBy(() -> client.extract("a.pdf", null)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void requiresAServiceTokenAndAPlainHttpUrl() {
    assertThatThrownBy(() -> new ExtractorClient("http://extractor:8080", "short", JsonMapper.builder().build(), builder))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("EXTRACTOR_API_TOKEN");
    assertThatThrownBy(
        () -> new ExtractorClient("http://user:pw@extractor:8080", TOKEN, JsonMapper.builder().build(), builder))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("EXTRACTOR_BASE_URL");
  }

  @Test
  void asksForTheScannedVersionWithoutStoringACopyAndReturnsTheMarkdown() {
    server.expect(requestTo(URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer " + TOKEN))
        .andExpect(content().json("""
            {"key":"uploads/w/report.pdf","store":false,"etag":"\\"v1\\""}
            """, org.springframework.test.json.JsonCompareMode.STRICT))
        .andRespond(withSuccess("""
            {"key":"uploads/w/report.pdf","outputKey":null,"characters":8,"markdown":"# Report"}
            """, MediaType.APPLICATION_JSON));

    assertThat(client().extract("uploads/w/report.pdf", "\"v1\"")).isEqualTo("# Report");
    server.verify();
  }

  @Test
  void keepsRetryableAndPermanentStatusesApart() {
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"Extractor is busy; retry later\"}"));
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.CONFLICT)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"Object changed since it was scanned\"}"));
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
    ExtractorClient client = client();

    assertThatThrownBy(() -> client.extract("a.pdf", null))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(error.getReason()).isEqualTo("Extractor: Extractor is busy; retry later");
        });
    assertThatThrownBy(() -> client.extract("a.pdf", "\"old\""))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    assertThatThrownBy(() -> client.extract("a.pdf", null))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
          assertThat(error.getReason()).doesNotContain(TOKEN);
        });
  }

  @Test
  void rejectsAResponseWithoutMarkdown() {
    server.expect(requestTo(URL)).andRespond(withSuccess("{\"key\":\"a.pdf\"}", MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client().extract("a.pdf", null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
  }

  private ExtractorClient client() {
    return new ExtractorClient("http://extractor:8080", TOKEN, JsonMapper.builder().build(), builder);
  }
}
