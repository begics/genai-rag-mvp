package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.testsupport.StubServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ArxivClientTest {
  private static final String OAI_ERROR = """
      <?xml version="1.0" encoding="UTF-8"?>
      <OAI-PMH xmlns="http://www.openarchives.org/OAI/2.0/">
        <responseDate>2026-12-18T12:00:00Z</responseDate>
        <request verb="GetRecord">http://oaipmh.arxiv.org/oai</request>
        <error code="%s">no record</error>
      </OAI-PMH>
      """;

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

  private ArxivClient client(Duration interval, Duration maxWait) {
    return new ArxivClient(fetcher, server.uri("/oai"), URI.create("https://arxiv.org/pdf"), interval, maxWait);
  }

  private static byte[] fixture() throws IOException {
    try (InputStream in = ArxivClientTest.class.getResourceAsStream("/scholarly/arxiv-1706.03762.xml")) {
      return in.readAllBytes();
    }
  }

  private static void assertStatus(Throwable failure, HttpStatus status) {
    assertThat(failure).isInstanceOfSatisfying(ResponseStatusException.class,
        refused -> assertThat(refused.getStatusCode()).isEqualTo(status));
  }

  @Test
  void readsTitleAuthorsAndLicenceFromARealOaiRecord() throws Exception {
    byte[] record = fixture();
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", record));

    var metadata = client(Duration.ZERO, Duration.ofSeconds(1)).metadata(PaperIds.arxiv("1706.03762v7"));

    assertThat(metadata.title()).isEqualTo("Attention Is All You Need");
    assertThat(metadata.authors()).startsWith("Ashish Vaswani; Noam Shazeer; Niki Parmar")
        .endsWith("Lukasz Kaiser; Illia Polosukhin");
    assertThat(metadata.publishedYear()).isEqualTo(2017);
    assertThat(metadata.license()).isEqualTo("http://arxiv.org/licenses/nonexclusive-distrib/1.0/");
    assertThat(metadata.canonicalUrl()).isEqualTo("https://arxiv.org/abs/1706.03762");
    assertThat(metadata.pdfUrl()).isEqualTo(URI.create("https://arxiv.org/pdf/1706.03762"));
    assertThat(server.requests).singleElement().satisfies(uri -> assertThat(uri.getQuery())
        .contains("verb=GetRecord").contains("metadataPrefix=arXiv")
        .contains("identifier=oai:arXiv.org:1706.03762"));
  }

  @Test
  void anOldStyleIdentifierIsEncodedInTheRequest() {
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", OAI_ERROR.formatted("idDoesNotExist")));

    assertStatus(org.assertj.core.api.Assertions.catchThrowable(() ->
        client(Duration.ZERO, Duration.ofSeconds(1)).metadata(PaperIds.arxiv("hep-th/9901001"))), HttpStatus.NOT_FOUND);
    assertThat(server.requests.getFirst().getRawQuery()).contains("identifier=oai%3AarXiv.org%3Ahep-th%2F9901001");
  }

  @Test
  void otherOaiErrorsAndBusyAnswersAreReportedAsSuch() {
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", OAI_ERROR.formatted("badArgument")));
    var arxiv = client(Duration.ZERO, Duration.ofSeconds(1));
    assertStatus(org.assertj.core.api.Assertions.catchThrowable(() -> arxiv.metadata(PaperIds.arxiv("1706.03762"))),
        HttpStatus.BAD_GATEWAY);
  }

  @Test
  void aBusyOrFailingArxivIsNotMistakenForAMissingPaper() {
    server.on("/oai", exchange -> StubServer.respond(exchange,
        server.requests.size() == 1 ? 503 : 500, "text/plain", "busy"));
    var arxiv = client(Duration.ZERO, Duration.ofSeconds(1));
    assertStatus(org.assertj.core.api.Assertions.catchThrowable(() -> arxiv.metadata(PaperIds.arxiv("1706.03762"))),
        HttpStatus.SERVICE_UNAVAILABLE);
    assertStatus(org.assertj.core.api.Assertions.catchThrowable(() -> arxiv.metadata(PaperIds.arxiv("1706.03762"))),
        HttpStatus.BAD_GATEWAY);
  }

  @Test
  void aResponseWithADoctypeIsRefusedSoEntitiesCannotBeExpanded() {
    String xxe = """
        <?xml version="1.0"?>
        <!DOCTYPE r [<!ENTITY secret SYSTEM "file:///etc/hostname">]>
        <OAI-PMH xmlns="http://www.openarchives.org/OAI/2.0/"><GetRecord><record><metadata>
        <arXiv xmlns="http://arxiv.org/OAI/arXiv/"><title>&secret;</title>
        <license>http://creativecommons.org/licenses/by/4.0/</license></arXiv>
        </metadata></record></GetRecord></OAI-PMH>
        """;
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", xxe));

    assertStatus(org.assertj.core.api.Assertions.catchThrowable(() ->
        client(Duration.ZERO, Duration.ofSeconds(1)).metadata(PaperIds.arxiv("1706.03762"))), HttpStatus.BAD_GATEWAY);
  }

  @Test
  void aRecordWithoutLicenceOrAuthorsGivesNullsRatherThanEmptyStrings() {
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", """
        <OAI-PMH xmlns="http://www.openarchives.org/OAI/2.0/"><GetRecord><record><metadata>
        <arXiv xmlns="http://arxiv.org/OAI/arXiv/"><id>hep-th/9901001</id>
        <title>  An   old
           paper </title></arXiv>
        </metadata></record></GetRecord></OAI-PMH>
        """));

    var metadata = client(Duration.ZERO, Duration.ofSeconds(1)).metadata(PaperIds.arxiv("hep-th/9901001"));

    assertThat(metadata.title()).isEqualTo("An old paper");
    assertThat(metadata.license()).isNull();
    assertThat(metadata.authors()).isNull();
    assertThat(metadata.publishedYear()).isEqualTo(1999);
  }

  @Test
  void aResponseWithoutARecordIsABadGateway() {
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml",
        "<OAI-PMH xmlns=\"http://www.openarchives.org/OAI/2.0/\"/>"));
    assertStatus(org.assertj.core.api.Assertions.catchThrowable(() ->
        client(Duration.ZERO, Duration.ofSeconds(1)).metadata(PaperIds.arxiv("1706.03762"))), HttpStatus.BAD_GATEWAY);
  }

  @Test
  void spacesRequestsOutAndRefusesWhenTheQueueIsTooLong() throws Exception {
    byte[] record = fixture();
    server.on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", record));
    var spaced = client(Duration.ofMillis(400), Duration.ofSeconds(1));

    long start = System.nanoTime();
    spaced.metadata(PaperIds.arxiv("1706.03762"));
    spaced.metadata(PaperIds.arxiv("1706.03762"));
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(380));

    var queued = client(Duration.ofSeconds(30), Duration.ofSeconds(1));
    queued.metadata(PaperIds.arxiv("1706.03762"));
    assertThatThrownBy(() -> queued.metadata(PaperIds.arxiv("1706.03762")))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            refused -> assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
  }
}
