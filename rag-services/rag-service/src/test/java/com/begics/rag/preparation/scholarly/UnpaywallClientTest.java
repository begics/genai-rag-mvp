package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.begics.rag.testsupport.StubServer;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class UnpaywallClientTest {
  private StubServer server;
  private SafeHttpFetcher fetcher;

  @BeforeEach
  void start() throws Exception {
    server = new StubServer();
    fetcher = LoopbackFetcher.create();
  }

  @AfterEach
  void stop() throws Exception {
    fetcher.close();
    server.close();
  }

  private UnpaywallClient client(String email) {
    return new UnpaywallClient(fetcher, server.uri("/v2"), email, new LicensePolicy(LicensePolicy.DEFAULT_ALLOWED),
        JsonMapper.builder().build());
  }

  private void answer(String json) {
    server.on("/v2", exchange -> StubServer.respond(exchange, 200, "application/json", json));
  }

  private static void assertStatus(Throwable failure, HttpStatus status, String message) {
    assertThat(failure).isInstanceOfSatisfying(ResponseStatusException.class, refused -> {
      assertThat(refused.getStatusCode()).isEqualTo(status);
      assertThat(refused.getReason()).contains(message);
    });
  }

  @Test
  void usesTheBestOpenAccessLocationWhenItsLicenceIsAllowed() {
    answer("""
        {"doi":"10.1371/journal.pone.0000308","title":"  The   Problem\\n of X ","year":2007,"is_oa":true,
         "best_oa_location":{"url_for_pdf":"https://journals.plos.org/x.pdf","license":"cc-by"},
         "oa_locations":[{"url_for_pdf":"https://journals.plos.org/x.pdf","license":"cc-by"}],
         "z_authors":[{"given":"Ada","family":"Lovelace"},{"family":"Turing"},{"given":"  "}]}
        """);

    var metadata = client("ops@example.org").metadata("10.1371/journal.pone.0000308");

    assertThat(metadata.title()).isEqualTo("The Problem of X");
    assertThat(metadata.authors()).isEqualTo("Ada Lovelace; Turing");
    assertThat(metadata.publishedYear()).isEqualTo(2007);
    assertThat(metadata.license()).isEqualTo("cc-by");
    assertThat(metadata.canonicalUrl()).isEqualTo("https://doi.org/10.1371/journal.pone.0000308");
    assertThat(metadata.pdfUrl()).isEqualTo(URI.create("https://journals.plos.org/x.pdf"));
    assertThat(server.requests).singleElement().satisfies(uri -> {
      assertThat(uri.getRawPath()).isEqualTo("/v2/10.1371/journal.pone.0000308");
      assertThat(uri.getRawQuery()).isEqualTo("email=ops%40example.org");
    });
  }

  @Test
  void fallsBackToAnotherLocationWhoseLicenceIsAllowed() {
    answer("""
        {"is_oa":true,"year":"2020",
         "best_oa_location":{"url_for_pdf":"https://publisher.example/a.pdf","license":null},
         "oa_locations":[{"url_for_pdf":"https://publisher.example/a.pdf","license":null},
                         {"url_for_pdf":null,"license":"cc-by"},
                         {"url_for_pdf":"https://repository.example/a.pdf","license":"cc-by-nc"}]}
        """);

    var metadata = client("ops@example.org").metadata("10.1000/abc");

    assertThat(metadata.pdfUrl()).isEqualTo(URI.create("https://repository.example/a.pdf"));
    assertThat(metadata.license()).isEqualTo("cc-by-nc");
    assertThat(metadata.publishedYear()).isNull();
    assertThat(metadata.title()).isNull();
  }

  @Test
  void refusesAPaperWhoseOnlyPdfHasNoUsableLicence() {
    answer("""
        {"is_oa":true,"best_oa_location":{"url_for_pdf":"https://publisher.example/a.pdf","license":"implied-oa"}}
        """);
    assertStatus(catchThrowable(() -> client("ops@example.org").metadata("10.1000/abc")),
        HttpStatus.UNPROCESSABLE_CONTENT, "licence: implied-oa");
  }

  @Test
  void refusesClosedPapersAndOpenOnesWithoutAPdf() {
    answer("""
        {"is_oa":false,"best_oa_location":null,"oa_locations":[]}
        """);
    assertStatus(catchThrowable(() -> client("ops@example.org").metadata("10.1000/closed")),
        HttpStatus.UNPROCESSABLE_CONTENT, "not open access");
  }

  @Test
  void refusesOpenPapersWithoutAPdfLink() {
    answer("""
        {"is_oa":true,"best_oa_location":{"url_for_pdf":null,"url":"https://landing.example","license":"cc-by"},
         "oa_locations":[{"url_for_pdf":"not a url","license":"cc-by"}]}
        """);
    assertStatus(catchThrowable(() -> client("ops@example.org").metadata("10.1000/landing")),
        HttpStatus.UNPROCESSABLE_CONTENT, "No open-access PDF");
  }

  @Test
  void reportsUnknownDoisBusyAnswersAndUnreadableResponses() {
    server.on("/v2", exchange -> {
      int call = server.requests.size();
      if (call == 1) {
        StubServer.respond(exchange, 404, "application/json", "{\"error\":true}");
      } else if (call == 2) {
        StubServer.respond(exchange, 429, "application/json", "{}");
      } else if (call == 3) {
        StubServer.respond(exchange, 500, "text/plain", "oops");
      } else {
        StubServer.respond(exchange, 200, "application/json", "{not json");
      }
    });
    var unpaywall = client("ops@example.org");
    assertStatus(catchThrowable(() -> unpaywall.metadata("10.1000/x")), HttpStatus.NOT_FOUND, "10.1000/x");
    assertStatus(catchThrowable(() -> unpaywall.metadata("10.1000/x")), HttpStatus.SERVICE_UNAVAILABLE, "busy");
    assertStatus(catchThrowable(() -> unpaywall.metadata("10.1000/x")), HttpStatus.BAD_GATEWAY, "500");
    assertStatus(catchThrowable(() -> unpaywall.metadata("10.1000/x")), HttpStatus.BAD_GATEWAY, "could not be read");
  }

  @Test
  void refusesWithoutContactingUnpaywallWhenNoEmailIsConfigured() {
    answer("{}");
    assertStatus(catchThrowable(() -> client("  ").metadata("10.1000/x")), HttpStatus.SERVICE_UNAVAILABLE,
        "RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL");
    assertStatus(catchThrowable(() -> client(null).metadata("10.1000/x")), HttpStatus.SERVICE_UNAVAILABLE,
        "contact email");
    assertThat(server.requests).isEmpty();
    assertThat(client(" ").configured()).isFalse();
    assertThat(client("ops@example.org").configured()).isTrue();
  }

  @Test
  void encodesEverythingInTheDoiExceptItsSlashes() {
    assertThat(UnpaywallClient.encodePath("10.1002/(sici)1097-4571(199806)49:8<693::aid-asi4>3.0.co;2-0"))
        .isEqualTo("10.1002/%28sici%291097-4571%28199806%2949%3A8%3C693%3A%3Aaid-asi4%3E3.0.co%3B2-0");
    assertThat(UnpaywallClient.encodePath("10.1000/a b?c#d/e")).isEqualTo("10.1000/a%20b%3Fc%23d/e");
  }
}
