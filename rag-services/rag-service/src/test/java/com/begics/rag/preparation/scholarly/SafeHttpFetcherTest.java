package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.testsupport.StubServer;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class SafeHttpFetcherTest {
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

  private static void assertStatus(Throwable failure, HttpStatus status) {
    assertThat(failure).isInstanceOfSatisfying(ResponseStatusException.class,
        refused -> assertThat(refused.getStatusCode()).isEqualTo(status));
  }

  @Test
  void writesTheBodyOfASuccessfulResponse() {
    server.on("/paper", exchange -> StubServer.respond(exchange, 200, "application/pdf", "%PDF-1.7 body"));
    var body = new ByteArrayOutputStream();

    var fetched = fetcher.get(server.uri("/paper"), "application/pdf", 1_000, body);

    assertThat(fetched.status()).isEqualTo(200);
    assertThat(fetched.contentType()).isEqualTo("application/pdf");
    assertThat(body.toString(StandardCharsets.US_ASCII)).isEqualTo("%PDF-1.7 body");
    assertThat(server.userAgents).containsExactly("test-agent");
  }

  @Test
  void sendsExtraHeadersOnlyToTheHostThatWasAsked() {
    var keys = new java.util.concurrent.CopyOnWriteArrayList<String>();
    int port = server.uri("/").getPort();
    server.on("/start", exchange -> {
      keys.add("start:" + exchange.getRequestHeaders().getFirst("apiKey"));
      StubServer.redirect(exchange, "/same");
    });
    server.on("/same", exchange -> {
      keys.add("same:" + exchange.getRequestHeaders().getFirst("apiKey"));
      StubServer.redirect(exchange, "http://localhost:" + port + "/other");
    });
    server.on("/other", exchange -> {
      keys.add("other:" + exchange.getRequestHeaders().getFirst("apiKey"));
      StubServer.respond(exchange, 200, "application/json", "{}");
    });

    var fetched = fetcher.get(server.uri("/start"), "application/json", java.util.Map.of("apiKey", "secret"), 1_000,
        new ByteArrayOutputStream());

    assertThat(fetched.status()).isEqualTo(200);
    assertThat(keys).containsExactly("start:secret", "same:secret", "other:null");
  }

  @Test
  void returnsOtherStatusesWithoutTheirBody() {
    server.on("/missing", exchange -> StubServer.respond(exchange, 404, "text/html", "<html>not here</html>"));
    var body = new ByteArrayOutputStream();

    assertThat(fetcher.get(server.uri("/missing"), "*/*", 1_000, body).status()).isEqualTo(404);
    assertThat(body.size()).isZero();
  }

  @Test
  void refusesABodyOverTheLimitWhetherOrNotItsLengthIsAnnounced() {
    server.on("/announced", exchange -> StubServer.respond(exchange, 200, "application/pdf", new byte[2_000]));
    server.on("/chunked", exchange -> {
      exchange.sendResponseHeaders(200, 0);
      try (OutputStream out = exchange.getResponseBody()) {
        for (int i = 0; i < 100; i++) {
          out.write(new byte[100]);
        }
      }
    });

    for (String path : new String[] {"/announced", "/chunked"}) {
      var body = new ByteArrayOutputStream();
      assertStatus(catchFetch(server.uri(path), 1_000, body), HttpStatus.CONTENT_TOO_LARGE);
      assertThat(body.size()).as(path).isLessThanOrEqualTo(1_000);
    }
  }

  @Test
  void followsRelativeAndAbsoluteRedirectsAndReportsWhereItEnded() {
    server.on("/start", exchange -> StubServer.redirect(exchange, "/middle"));
    server.on("/middle", exchange -> StubServer.redirect(exchange, server.uri("/end").toString()));
    server.on("/end", exchange -> StubServer.respond(exchange, 200, "application/pdf", "%PDF-"));

    var fetched = fetcher.get(server.uri("/start"), "*/*", 100, new ByteArrayOutputStream());

    assertThat(fetched.finalUri()).isEqualTo(server.uri("/end"));
  }

  @Test
  void appliesTheUrlRulesToEveryHopNotOnlyTheFirst() throws Exception {
    // In production the URL rules are what keep a redirect on HTTPS and port 443; the stub only speaks HTTP, so
    // this observes that the rules run for each hop.
    server.on("/start", exchange -> StubServer.redirect(exchange, "/middle"));
    server.on("/middle", exchange -> StubServer.redirect(exchange, "/end"));
    server.on("/end", exchange -> StubServer.respond(exchange, 200, "application/pdf", "%PDF-"));
    var checked = new java.util.concurrent.CopyOnWriteArrayList<URI>();
    try (var observed = new SafeHttpFetcher(address -> address.isLoopbackAddress(), false, Duration.ofSeconds(2),
        Duration.ofSeconds(2), Duration.ofSeconds(5), "test-agent") {
      @Override
      void check(URI uri) {
        checked.add(uri);
        super.check(uri);
      }
    }) {
      observed.get(server.uri("/start"), "*/*", 100, new ByteArrayOutputStream());
    }
    assertThat(checked).containsExactly(server.uri("/start"), server.uri("/middle"), server.uri("/end"));
  }

  @Test
  void stopsAfterThreeRedirects() {
    server.on("/loop", exchange -> StubServer.redirect(exchange, "/loop"));

    assertStatus(catchFetch(server.uri("/loop"), 100, new ByteArrayOutputStream()), HttpStatus.BAD_GATEWAY);
    assertThat(server.requests).hasSize(SafeHttpFetcher.MAX_REDIRECTS + 1);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "http://10.0.0.1/internal", "http://169.254.169.254/latest/meta-data/", "http://[::ffff:a00:1]/x",
      "http://[fd00::1]/x", "ftp://127.0.0.1/x", "file:///etc/passwd", "http://user:secret@127.0.0.1/x",
      "http://2130706433/x"})
  void checksEveryRedirectTargetBeforeConnecting(String target) {
    server.on("/start", exchange -> StubServer.redirect(exchange, target));

    assertStatus(catchFetch(server.uri("/start"), 100, new ByteArrayOutputStream()), HttpStatus.BAD_GATEWAY);
    assertThat(server.requests).hasSize(1);
  }

  @Test
  void refusesAHostNameThatResolvesToABlockedAddress() throws Exception {
    server.on("/x", exchange -> StubServer.respond(exchange, 200, "text/plain", "reached"));
    URI byName = URI.create("http://localhost:" + server.uri("/x").getPort() + "/x");
    try (var publicOnly = new SafeHttpFetcher(AddressPolicy.publicOnly(), false, Duration.ofSeconds(2),
        Duration.ofSeconds(2), Duration.ofSeconds(5), "test-agent")) {
      var failure = catchThrowable(() -> publicOnly.get(byName, "*/*", 100, new ByteArrayOutputStream()));
      assertStatus(failure, HttpStatus.BAD_GATEWAY);
      assertThat(failure).hasMessageContaining("address this server does not download from");
    }
    assertThat(server.requests).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "http://example.org/paper.pdf", "https://127.0.0.1/paper.pdf", "https://[::1]/paper.pdf",
      "https://example.org:8443/paper.pdf", "https://user@example.org/paper.pdf", "https:///paper.pdf"})
  void inProductionOnlyHttpsOnTheDefaultPortToAPublicHostIsAccepted(String url) {
    var production = new SafeHttpFetcher(AddressPolicy.publicOnly(), true, Duration.ofSeconds(1),
        Duration.ofSeconds(1), Duration.ofSeconds(1), "test-agent");
    assertThatThrownBy(() -> production.check(URI.create(url)))
        .isInstanceOf(ResponseStatusException.class);
  }

  @Test
  void productionAcceptsAPublicHttpsUrl() {
    var production = new SafeHttpFetcher(AddressPolicy.publicOnly(), true, Duration.ofSeconds(1),
        Duration.ofSeconds(1), Duration.ofSeconds(1), "test-agent");
    production.check(URI.create("https://arxiv.org/pdf/1706.03762"));
    production.check(URI.create("https://arxiv.org:443/pdf/1706.03762"));
  }

  @Test
  void aServerThatStopsSendingTimesOut() throws Exception {
    server.on("/stall", exchange -> {
      exchange.sendResponseHeaders(200, 1_000);
      exchange.getResponseBody().write(new byte[10]);
      exchange.getResponseBody().flush();
      sleep(2_000);
    });
    try (var impatient = LoopbackFetcher.create(Duration.ofMillis(300), Duration.ofSeconds(5))) {
      assertStatus(catchThrowable(() -> impatient.get(server.uri("/stall"), "*/*", 10_000,
          new ByteArrayOutputStream())), HttpStatus.GATEWAY_TIMEOUT);
    }
  }

  @Test
  void aServerThatTricklesIsStoppedByTheOverallDeadline() throws Exception {
    server.on("/trickle", exchange -> {
      exchange.sendResponseHeaders(200, 0);
      try (OutputStream out = exchange.getResponseBody()) {
        for (int i = 0; i < 40; i++) {
          out.write('x');
          out.flush();
          sleep(100);
        }
      } catch (java.io.IOException clientGone) {
        // expected once the fetcher gives up
      }
    });
    try (var deadline = LoopbackFetcher.create(Duration.ofSeconds(2), Duration.ofMillis(500))) {
      assertStatus(catchThrowable(() -> deadline.get(server.uri("/trickle"), "*/*", 10_000,
          new ByteArrayOutputStream())), HttpStatus.GATEWAY_TIMEOUT);
    }
  }

  @Test
  void anUnreachableHostIsABadGateway() throws Exception {
    URI closed = server.uri("/x");
    server.close();
    assertStatus(catchFetch(closed, 100, new ByteArrayOutputStream()), HttpStatus.BAD_GATEWAY);
  }

  private Throwable catchFetch(URI uri, long max, OutputStream body) {
    return catchThrowable(() -> fetcher.get(uri, "*/*", max, body));
  }

  private static Throwable catchThrowable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    return org.assertj.core.api.Assertions.catchThrowable(call);
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
