package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.preparation.scholarly.OpenTextSources.Source;
import com.begics.rag.testsupport.StubServer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/** Each open text source against a local server answering in the source's real shape. */
class OpenTextSourcesTest {
  private static final String WORDS = "It is a truth universally acknowledged, that a single man in possession of "
      + "a good fortune, must be in want of a wife. ";
  private StubServer server;
  private SafeHttpFetcher fetcher;
  private OpenTextSources sources;

  @BeforeEach
  void start() throws Exception {
    server = new StubServer();
    fetcher = LoopbackFetcher.create();
    sources = new OpenTextSources(fetcher, JsonMapper.builder().build(), new OpenTextSources.Endpoints(
        server.uri("/gutendex/"), "127.0.0.1", server.uri("/archive/"), server.uri("/ct/"), server.uri("/fda"),
        server.uri("/eurlex"), server.uri("/fedlex"), "127.0.0.1"));
  }

  @AfterEach
  void stop() throws Exception {
    fetcher.close();
    server.close();
  }

  private static void assertStatus(Runnable call, HttpStatus status, String message) {
    assertThatThrownBy(call::run).isInstanceOfSatisfying(ResponseStatusException.class, refused -> {
      assertThat(refused.getStatusCode()).isEqualTo(status);
      assertThat(refused.getReason()).contains(message);
    });
  }

  @Test
  void aGutenbergBookIsItsTextWithoutTheLicenceHeaderAndFooter() {
    server.on("/gutendex/1342/", exchange -> StubServer.respond(exchange, 200, "application/json", """
        {"id":1342,"title":"Pride and Prejudice","authors":[{"name":"Austen, Jane"}],"copyright":false,
         "formats":{"text/html":"%1$s","text/plain; charset=us-ascii":"%2$s","text/plain; charset=utf-8":"%3$s"}}"""
        .formatted(server.uri("/book.html"), server.uri("/ascii.txt"), server.uri("/pg1342.txt"))));
    server.on("/pg1342.txt", exchange -> StubServer.respond(exchange, 200, "text/plain", """
        The Project Gutenberg eBook of Pride and Prejudice
        *** START OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***
        Chapter 1
        %s
        *** END OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***
        Licence text that must not be indexed.""".formatted(WORDS)));

    var book = sources.fetch(Source.GUTENBERG, "1342");

    String text = new String(book.content(), StandardCharsets.UTF_8);
    assertThat(text).startsWith("Chapter 1").contains("truth universally acknowledged")
        .doesNotContain("Project Gutenberg").doesNotContain("Licence text");
    assertThat(book.title()).isEqualTo("Pride and Prejudice");
    assertThat(book.authors()).isEqualTo("Austen, Jane");
    assertThat(book.extension()).isEqualTo("txt");
    assertThat(book.url()).isEqualTo("https://www.gutenberg.org/ebooks/1342");
    assertThat(book.license()).startsWith("public-domain-us");
  }

  @Test
  void aGutenbergBookUnderCopyrightOrWithATextElsewhereIsRefused() {
    server.on("/gutendex/1/", exchange -> StubServer.respond(exchange, 200, "application/json",
        "{\"title\":\"Recent\",\"copyright\":true,\"formats\":{}}"));
    server.on("/gutendex/2/", exchange -> StubServer.respond(exchange, 200, "application/json",
        "{\"title\":\"Elsewhere\",\"copyright\":false,\"formats\":{\"text/plain\":\"https://evil.example/x.txt\"}}"));
    server.on("/gutendex/3/", exchange -> StubServer.respond(exchange, 404, "application/json", "{}"));

    assertStatus(() -> sources.fetch(Source.GUTENBERG, "1"), HttpStatus.UNPROCESSABLE_CONTENT, "free of copyright");
    assertStatus(() -> sources.fetch(Source.GUTENBERG, "2"), HttpStatus.NOT_FOUND, "no plain-text edition");
    assertStatus(() -> sources.fetch(Source.GUTENBERG, "3"), HttpStatus.NOT_FOUND, "no such item");
  }

  @Test
  void anInternetArchiveTextNeedsAnOpenLicenceAndReadableOcr() {
    server.on("/archive/metadata/pride00aust", exchange -> StubServer.respond(exchange, 200, "application/json", """
        {"metadata":{"title":"Pride and prejudice","creator":["Austen, Jane"],"date":"1918",
          "licenseurl":"https://creativecommons.org/publicdomain/mark/1.0/"},
         "files":[{"name":"pride00aust.pdf"},{"name":"../escape_djvu.txt"},{"name":"Pride (1918)_djvu.txt"}]}"""));
    server.on("/archive/download/pride00aust/Pride (1918)_djvu.txt",
        exchange -> StubServer.respond(exchange, 200, "text/plain", WORDS.repeat(10)));
    server.on("/archive/metadata/closed", exchange -> StubServer.respond(exchange, 200, "application/json",
        "{\"metadata\":{\"title\":\"Closed\",\"licenseurl\":\"https://example.org/all-rights\"},\"files\":[]}"));
    server.on("/archive/metadata/noisy", exchange -> StubServer.respond(exchange, 200, "application/json",
        "{\"metadata\":{\"possible-copyright-status\":\"NOT_IN_COPYRIGHT\"},\"files\":[{\"name\":\"noisy_djvu.txt\"}]}"));
    server.on("/archive/download/noisy/noisy_djvu.txt",
        exchange -> StubServer.respond(exchange, 200, "text/plain", "1l| ,., ;;' 0O0 %$# ~~ ".repeat(30)));

    var text = sources.fetch(Source.INTERNET_ARCHIVE, "pride00aust");
    assertThat(server.requests.getLast().getRawPath())
        .isEqualTo("/archive/download/pride00aust/Pride%20%281918%29_djvu.txt");
    assertThat(text.year()).isEqualTo(1918);
    assertThat(text.authors()).isEqualTo("Austen, Jane");
    assertThat(text.license()).contains("creativecommons.org/publicdomain");
    assertThat(new String(text.content(), StandardCharsets.UTF_8)).contains("truth universally");

    assertStatus(() -> sources.fetch(Source.INTERNET_ARCHIVE, "closed"), HttpStatus.UNPROCESSABLE_CONTENT,
        "Creative Commons");
    assertStatus(() -> sources.fetch(Source.INTERNET_ARCHIVE, "noisy"), HttpStatus.UNPROCESSABLE_CONTENT, "too poor");
  }

  @Test
  void aClinicalStudyBecomesMarkdownWithItsMainSections() {
    server.on("/ct/NCT01045447", exchange -> StubServer.respond(exchange, 200, "application/json", """
        {"protocolSection":{"identificationModule":{"nctId":"NCT01045447","briefTitle":"Insulin study",
          "officialTitle":"A 26-week trial"},"statusModule":{"overallStatus":"COMPLETED","startDateStruct":{"date":"2010-01"}},
          "sponsorCollaboratorsModule":{"leadSponsor":{"name":"Novo Nordisk A/S"}},
          "conditionsModule":{"conditions":["Diabetes Mellitus, Type 2"]},
          "armsInterventionsModule":{"interventions":[{"type":"DRUG","name":"insulin degludec"}]},
          "descriptionModule":{"briefSummary":"Conducted in Africa."},
          "eligibilityModule":{"eligibilityCriteria":"Adults with type 2 diabetes"},
          "outcomesModule":{"primaryOutcomes":[{"measure":"Change in HbA1c"}]}}}"""));

    var study = sources.fetch(Source.CLINICAL_TRIALS, "NCT01045447");

    String md = new String(study.content(), StandardCharsets.UTF_8);
    assertThat(md).startsWith("# Insulin study\n").contains("**Sponsor:** Novo Nordisk A/S")
        .contains("**Interventions:** insulin degludec (DRUG)").contains("## Eligibility\n\nAdults with type 2 diabetes")
        .contains("## Primary outcomes\n\n- Change in HbA1c");
    assertThat(study.extension()).isEqualTo("md");
    assertThat(study.year()).isEqualTo(2010);
    assertThat(study.url()).isEqualTo("https://clinicaltrials.gov/study/NCT01045447");
  }

  @Test
  void aDrugLabelIsLookedUpBySetIdAndKeepsItsSectionsInOrder() {
    server.on("/fda", exchange -> {
      assertThat(exchange.getRequestURI().getQuery()).isEqualTo("search=set_id:\"00653b7c-7099-487e-9a01-e89781c21323\"&limit=1");
      StubServer.respond(exchange, 200, "application/json", """
          {"results":[{"set_id":"00653b7c-7099-487e-9a01-e89781c21323","effective_time":"20260429",
            "openfda":{"brand_name":["Ibuprofen Dye Free"],"generic_name":["IBUPROFEN"],"manufacturer_name":["CVS Pharmacy"]},
            "warnings":["Allergy alert"],"indications_and_usage":["Uses: relieves minor aches"]}]}""");
    });

    var label = sources.fetch(Source.OPENFDA, "00653b7c-7099-487e-9a01-e89781c21323");

    String md = new String(label.content(), StandardCharsets.UTF_8);
    assertThat(md).startsWith("# Ibuprofen Dye Free (IBUPROFEN)\n");
    assertThat(md.indexOf("## Indications and usage")).isPositive().isLessThan(md.indexOf("## Warnings"));
    assertThat(label.authors()).isEqualTo("CVS Pharmacy");
    assertThat(label.year()).isEqualTo(2026);
  }

  @Test
  void anEuActIsItsHtmlForTheDocumentConverter() {
    server.on("/eurlex", exchange -> StubServer.respond(exchange, 200, "text/html; charset=UTF-8", """
        <?xml version="1.0" encoding="UTF-8"?><!DOCTYPE html><html><head><title>L_2016119EN.01000101.xml</title></head>
        <body><p class="oj-doc-ti" id="d1"><span>REGULATION (EU) 2016/679</span></p><p class="oj-doc-ti">of 27 April 2016</p>
        <p class="oj-doc-ti">on the protection of natural persons &amp; data</p><p class="oj-doc-ti">ignored fourth</p>
        <p>Article 1</p></body></html>"""));

    var act = sources.fetch(Source.EUR_LEX, "32016R0679");

    assertThat(act.title()).isEqualTo("REGULATION (EU) 2016/679 of 27 April 2016 on the protection of natural persons & data");
    assertThat(OpenTextSources.actTitle("<html><title>x.xml</title></html>", "32016R0679"))
        .isEqualTo("EU act CELEX 32016R0679");
    assertThat(act.extension()).isEqualTo("html");
    assertThat(act.year()).isEqualTo(2016);
    assertThat(act.url()).isEqualTo("https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=CELEX:32016R0679");
    assertThat(server.requests.getLast().getQuery()).isEqualTo("uri=CELEX:32016R0679");
  }

  @Test
  void aSwissFederalActIsFetchedFromFedlexAsHtml() {
    String fileUrl = server.uri("/fedlex-doc/cc-2022-491.html").toString();
    String workUrl = server.uri("/eli/cc/2022/491").toString();
    server.on("/fedlex", exchange -> {
      String query = exchange.getRequestURI().getQuery();
      assertThat(query).contains("\"235.1\"^^<https://fedlex.data.admin.ch/vocabulary/notation-type/id-systematique>");
      StubServer.respond(exchange, 200, "application/sparql-results+json", """
          {"results":{"bindings":[{"work":{"value":"%s"},
            "title":{"value":"Bundesgesetz über den Datenschutz (DSG)"},
            "date":{"value":"2020-09-25"},
            "fileUrl":{"value":"%s"}}]}}""".formatted(workUrl, fileUrl));
    });
    server.on("/fedlex-doc/cc-2022-491.html", exchange -> StubServer.respond(exchange, 200, "text/html; charset=UTF-8",
        "<!DOCTYPE html><html><head><title>SR 235.1</title></head><body><h1>DSG</h1><p>Art. 1 Zweck</p></body></html>"));

    var act = sources.fetch(Source.FEDLEX, "235.1");

    assertThat(act.title()).isEqualTo("Bundesgesetz über den Datenschutz (DSG)");
    assertThat(act.authors()).isEqualTo("Swiss Confederation (Fedlex)");
    assertThat(act.year()).isEqualTo(2020);
    assertThat(act.license()).isEqualTo("free-of-copyright (Art. 5 URG, Fedlex)");
    assertThat(act.url()).isEqualTo(workUrl);
    assertThat(act.extension()).isEqualTo("html");
    assertThat(new String(act.content(), StandardCharsets.UTF_8)).contains("Art. 1 Zweck");
  }

  @Test
  void theFedlexQueryFollowsFedlexsRealDataModel() {
    String query = OpenTextSources.fedlexQuery("235.1", java.time.LocalDate.of(2026, 12, 23));

    // The SR number is a typed literal; a plain "235.1" matches nothing in Fedlex.
    assertThat(query).contains(
        "skos:notation \"235.1\"^^<https://fedlex.data.admin.ch/vocabulary/notation-type/id-systematique>");
    // Act → expressions is isRealizedBy; the text is on dated versions that are members of the act.
    assertThat(query).contains("?work a jolux:ConsolidationAbstract ; jolux:inForceStatus ?status ; "
            + "jolux:isRealizedBy ?workExpr")
        .contains("?version jolux:isMemberOf ?work ; jolux:dateApplicability ?applicable ; jolux:isRealizedBy ?expr")
        .contains("?expr jolux:language <http://publications.europa.eu/resource/authority/language/DEU> ; "
            + "jolux:isEmbodiedBy ?man")
        .doesNotContain("jolux:realizes ");
    // No version that only applies later, and the act in force before a repealed one under the same SR number.
    assertThat(query).contains("FILTER(?applicable <= \"2026-12-23\"^^<http://www.w3.org/2001/XMLSchema#date>)")
        .contains("ORDER BY DESC(?status = <https://fedlex.data.admin.ch/vocabulary/enforcement-status/0>) "
            + "DESC(?applicable) LIMIT 1");
  }

  @Test
  void fedlexRefusesOffSiteOrMissingHtmlAndInvalidSrNumbers() {
    server.on("/fedlex", exchange -> {
      String q = exchange.getRequestURI().getQuery();
      if (q.contains("999.9")) {
        StubServer.respond(exchange, 200, "application/sparql-results+json", "{\"results\":{\"bindings\":[]}}");
      } else {
        StubServer.respond(exchange, 200, "application/sparql-results+json", """
            {"results":{"bindings":[{"title":{"value":"Off-site"},
              "fileUrl":{"value":"https://evil.example/act.html"}}]}}""");
      }
    });

    assertStatus(() -> sources.fetch(Source.FEDLEX, "999.9"), HttpStatus.NOT_FOUND, "no consolidated HTML act");
    assertStatus(() -> sources.fetch(Source.FEDLEX, "235.1"), HttpStatus.NOT_FOUND, "no HTML edition on Fedlex");
    for (String bad : new String[] {"235.1\" } DROP", "../x", "abc", "", null}) {
      assertStatus(() -> Source.FEDLEX.checkedId(bad), HttpStatus.BAD_REQUEST, "not a valid identifier");
    }
  }

  @Test
  void busyOrBrokenSourcesAreReportedAsSuch() {
    server.on("/ct/NCT00000001", exchange -> StubServer.respond(exchange, 429, "application/json", "{}"));
    server.on("/ct/NCT00000002", exchange -> StubServer.respond(exchange, 500, "application/json", "{}"));
    server.on("/ct/NCT00000003", exchange -> StubServer.respond(exchange, 200, "application/json", "not json"));
    server.on("/eurlex", exchange -> StubServer.respond(exchange, 200, "text/html", "Request blocked"));

    assertStatus(() -> sources.fetch(Source.CLINICAL_TRIALS, "NCT00000001"), HttpStatus.SERVICE_UNAVAILABLE, "busy");
    assertStatus(() -> sources.fetch(Source.CLINICAL_TRIALS, "NCT00000002"), HttpStatus.BAD_GATEWAY, "status 500");
    assertStatus(() -> sources.fetch(Source.CLINICAL_TRIALS, "NCT00000003"), HttpStatus.BAD_GATEWAY, "unreadable");
    assertStatus(() -> sources.fetch(Source.EUR_LEX, "32016R0679"), HttpStatus.UNPROCESSABLE_CONTENT, "did not return");
  }

  @Test
  void onlyKnownCatalogsAndWellFormedIdentifiersAreAccepted() {
    assertThat(Source.of(" gutenberg ")).isEqualTo(Source.GUTENBERG);
    assertStatus(() -> Source.of("arxiv"), HttpStatus.BAD_REQUEST, "does not offer");
    assertThat(Source.CLINICAL_TRIALS.checkedId(" NCT01045447 ")).isEqualTo("NCT01045447");
    for (var bad : new String[][] {{"GUTENBERG", "13a"}, {"INTERNET_ARCHIVE", "../x"}, {"CLINICAL_TRIALS", "NCT1"},
        {"OPENFDA", "not-a-uuid"}, {"EUR_LEX", "x y"}, {"EUR_LEX", null}}) {
      assertStatus(() -> Source.valueOf(bad[0]).checkedId(bad[1]), HttpStatus.BAD_REQUEST, "not a valid identifier");
    }
  }

  @Test
  void ocrQualityAndTheGutenbergBodyRules() {
    assertThat(OpenTextSources.readableOcr(WORDS.repeat(5))).isTrue();
    assertThat(OpenTextSources.readableOcr("short text")).isFalse();
    assertThat(OpenTextSources.gutenbergBody("No markers here\n")).isEqualTo("No markers here\n");
    assertThatThrownBy(() -> OpenTextSources.gutenbergBody("*** START OF THE PROJECT GUTENBERG EBOOK X ***\n"
        + "*** END OF THE PROJECT GUTENBERG EBOOK X ***")).isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(() -> OpenTextSources.utf8(new byte[] {(byte) 0xc3, 0x28})).isInstanceOf(ResponseStatusException.class);
    assertThat(OpenTextSources.utf8("﻿hello".getBytes(StandardCharsets.UTF_8))).isEqualTo("hello");
    assertThat(OpenTextSources.onSite("https://www.gutenberg.org/x", "gutenberg.org")).isNotNull();
    assertThat(OpenTextSources.onSite("https://gutenberg.org.evil.example/x", "gutenberg.org")).isNull();
    assertThat(OpenTextSources.onSite("https://user@www.gutenberg.org/x", "gutenberg.org")).isNull();
  }
}
