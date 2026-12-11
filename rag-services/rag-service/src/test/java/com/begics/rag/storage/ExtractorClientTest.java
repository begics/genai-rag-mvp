package com.begics.rag.storage;

import com.begics.rag.domain.DocumentLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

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
  void requiresABaseUrlAtConstruction() {
    assertThatThrownBy(() -> new ExtractorClient(" ", TOKEN, JsonMapper.builder().build(), builder))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("EXTRACTOR_BASE_URL");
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
  void asksForTheScannedVersionPersistsACopyAndReturnsTheMarkdown() {
    server.expect(requestTo(URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer " + TOKEN))
        .andExpect(content().json("""
            {"key":"uploads/w/report.pdf","store":true,"etag":"\\"v1\\""}
            """, org.springframework.test.json.JsonCompareMode.STRICT))
        .andRespond(withSuccess("""
            {"key":"uploads/w/report.pdf","outputKey":"extracted/uploads/w/report.pdf.md",
             "characters":8,"markdown":"# Report"}
            """, MediaType.APPLICATION_JSON));

    assertThat(client().extract("uploads/w/report.pdf", "\"v1\"")).isEqualTo("# Report");
    server.verify();
  }

  @Test
  void refusesToExtractWithoutTheScannedObjectVersion() {
    assertThatThrownBy(() -> client().extract("uploads/w/report.pdf", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("scanned S3 object ETag");
  }

  @Test
  void readsLayoutWhileKeepingLegacyResponsesUnknown() {
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/scan.pdf.md","markdown":"scanned",
         "layout":{"physicalPages":3,"detectedPictures":0,"detectedTables":2,
          "pageSpans":[{"start":0,"end":7,"pageNumber":2}],"pageTextHash":"%s"}}
        """.formatted(DocumentLayout.textHash("scanned")), MediaType.APPLICATION_JSON));
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/old.pdf.md","markdown":"old"}
        """, MediaType.APPLICATION_JSON));
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/slides.pptx.md","markdown":"slides",
         "layout":{"slideCount":3,"pageSpans":[]}}
        """, MediaType.APPLICATION_JSON));
    ExtractorClient client = client();

    assertThat(client.extractWithLayout("scan.pdf", "\"v1\"").layout())
        .isEqualTo(new DocumentLayout(3, 0, 2, java.util.List.of(new DocumentLayout.PageSpan(0, 7, 2)),
            DocumentLayout.textHash("scanned")));
    assertThat(client.extractWithLayout("old.pdf", "\"v1\"").layout()).isNull();
    assertThat(client.extractWithLayout("slides.pptx", "\"v1\"").layout())
        .isEqualTo(new DocumentLayout(null, null, null, java.util.List.of(), null, 3));
    server.verify();
  }

  @Test
  void rejectsPageSpansBeyondExtractedText() {
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/scan.pdf.md","markdown":"short",
         "layout":{"physicalPages":3,"pageSpans":[{"start":0,"end":9,"pageNumber":2}],
         "pageTextHash":"%s"}}
        """.formatted(DocumentLayout.textHash("short")), MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client().extractWithLayout("scan.pdf", "\"v1\""))
        .isInstanceOf(ResponseStatusException.class).hasMessageContaining("invalid page provenance");
  }

  @Test
  void rejectsMismatchedSinglePageTextHashWithoutSpans() {
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/scan.pdf.md","markdown":"modified",
         "layout":{"physicalPages":1,"pageTextHash":"%s"}}
        """.formatted(DocumentLayout.textHash("original")), MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client().extractWithLayout("scan.pdf", "\"v1\""))
        .isInstanceOf(ResponseStatusException.class).hasMessageContaining("invalid page provenance");
  }

  @Test
  void rejectsInvalidLayoutCounts() {
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/scan.pdf.md","markdown":"text",
         "layout":{"physicalPages":-1,"detectedPictures":0,"detectedTables":0}}
        """, MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client().extractWithLayout("scan.pdf", "\"v1\""))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
  }

  @Test
  void rejectsInvalidPresentationSlideCounts() {
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"outputKey":"extracted/slides.pptx.md","markdown":"text","layout":{"slideCount":0}}
        """, MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client().extractWithLayout("slides.pptx", "\"v1\""))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
  }

  @Test
  void keepsRetryableAndPermanentStatusesApart() {
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"Extractor is busy; retry later\"}"));
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.CONFLICT)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"Object changed since it was scanned\"}"));
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
    ExtractorClient client = client();

    assertThatThrownBy(() -> client.extract("a.pdf", "etag"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(error.getReason()).isEqualTo("Extractor: Extractor is busy; retry later");
        });
    assertThatThrownBy(() -> client.extract("a.pdf", "\"old\""))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    assertThatThrownBy(() -> client.extract("a.pdf", "etag"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
          assertThat(error.getReason()).doesNotContain(TOKEN);
        });
  }

  @Test
  void rejectsAResponseWithoutMarkdown() {
    server.expect(requestTo(URL)).andRespond(withSuccess("{\"key\":\"a.pdf\"}", MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client().extract("a.pdf", "etag"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
  }

  @Test
  void rejectsAResponseWithoutTheExpectedPersistedOutput() {
    server.expect(requestTo(URL)).andRespond(withSuccess("""
        {"key":"a.pdf","outputKey":null,"characters":2,"markdown":"ok"}
        """, MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client().extract("a.pdf", "etag"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> {
              assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
              assertThat(error.getReason()).contains("did not persist");
            });
  }

  private ExtractorClient client() {
    return new ExtractorClient("http://extractor:8080", TOKEN, JsonMapper.builder().build(), builder);
  }
}
