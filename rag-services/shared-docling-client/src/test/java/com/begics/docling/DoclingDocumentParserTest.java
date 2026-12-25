package com.begics.docling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.begics.rag.domain.DocumentLayout;
import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class DoclingDocumentParserTest {
  private RestClient.Builder builder;
  private MockRestServiceServer server;

  @BeforeEach
  void setUp() {
    builder = RestClient.builder().baseUrl("http://localhost:5001");
    server = MockRestServiceServer.bindTo(builder).build();
  }

  @Test
  void requestsMarkdownAndOcrForUploadedScannedPdf() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
        .andExpect(content().string(org.hamcrest.Matchers.allOf(
            org.hamcrest.Matchers.containsString("name=\"files\""),
            org.hamcrest.Matchers.containsString("filename=\"scan.pdf\""),
            org.hamcrest.Matchers.containsString("name=\"to_formats\""),
            org.hamcrest.Matchers.containsString("name=\"do_ocr\""),
            org.hamcrest.Matchers.containsString("true"))))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"# Recognized heading\\nExtracted text"}}
            """, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.extract("scan.pdf", "application/pdf", new byte[] {1, 2, 3}))
        .isEqualTo("# Recognized heading\nExtracted text");

    server.verify();
  }

  @Test
  void returnsPhysicalPdfPagesIncludingBlankPagesAndDetectedObjects() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"OCR text",
              "json_content":{"pages":{"1":{},"2":{},"3":{},"4":{}},
                "pictures":[{},{}],"tables":[{}]}}}
            """, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    var result = parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1});

    assertThat(result.markdown()).isEqualTo("OCR text");
    assertThat(result.layout()).isEqualTo(new DocumentLayout(4, 2, 1, List.of(),
        DocumentLayout.textHash("OCR text")));
    server.verify();
  }

  @Test
  void doesNotInferPhysicalPagesForGapsOfficeDocumentsOrMissingData() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"text",
              "json_content":{"pages":{"1":{},"3":{}},"pictures":[],"tables":[]}}}
            """, MediaType.APPLICATION_JSON));
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"text",
              "json_content":{"pages":{"1":{},"2":{}},"pictures":[]}}}
            """, MediaType.APPLICATION_JSON));
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"text"}}
            """, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.extractWithLayout("gaps.pdf", "application/pdf", new byte[] {1}).layout())
        .isEqualTo(new DocumentLayout(null, 0, 0));
    assertThat(parser.extractWithLayout("brief.docx", "application/vnd.openxmlformats-officedocument"
        + ".wordprocessingml.document", new byte[] {1}).layout())
        .isEqualTo(new DocumentLayout(null, 0, null));
    assertThat(parser.extractWithLayout("old.pdf", "application/pdf", new byte[] {1}).layout()).isNull();
    server.verify();
  }

  @Test
  void reportsContiguousPowerPointSlidesWithoutTreatingThemAsPdfPages() {
    for (String pageMap : List.of("{\"1\":{},\"2\":{},\"3\":{}}", "{\"1\":{},\"3\":{}}", "{}")) {
      expectHealthy();
      server.expect(requestTo("http://localhost:5001/v1/convert/file"))
          .andRespond(withSuccess("""
              {"status":"success","document":{"md_content":"text",
                "json_content":{"pages":%s,"pictures":[],"tables":[]}}}
              """.formatted(pageMap), MediaType.APPLICATION_JSON));
    }
    var parser = new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());
    String mime = "application/vnd.openxmlformats-officedocument.presentationml.presentation";

    var layout = parser.extractWithLayout("slides.pptx", mime, new byte[] {1}).layout();
    assertThat(layout.slideCount()).isEqualTo(3);
    assertThat(layout.physicalPages()).isNull();
    assertThat(layout.pageSpans()).isEmpty();
    assertThat(layout.pageTextHash()).isNull();
    assertThat(parser.extractWithLayout("slides.pptx", mime, new byte[] {1}).layout().slideCount()).isNull();
    assertThat(parser.extractWithLayout("slides.pptx", mime, new byte[] {1}).layout().slideCount()).isNull();
    server.verify();
  }

  @Test
  void mapsOnlyUniqueStructuredTextAndValidPageSpansIntoMarkdown() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"## Alpha 😀\\n\\n## Omega",
              "json_content":{"pages":{"1":{},"2":{},"3":{}},"texts":[
                {"text":"Alpha 😀","prov":[{"page_no":1,"charspan":[0,7]}]},
                {"text":"Omega","prov":[{"page_no":3,"charspan":[0,5]}]}
              ]}}}
            """, MediaType.APPLICATION_JSON));
    var parser = new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    var result = parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1});

    assertThat(result.layout().pageSpans()).containsExactly(
        new DocumentLayout.PageSpan(3, 11, 1), new DocumentLayout.PageSpan(16, 21, 3));
    server.verify();
  }

  @Test
  void avoidsRepeatedOrConflictingStructuredProvenance() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"repeat repeat overlap",
              "json_content":{"pages":{"1":{},"2":{}},"texts":[
                {"text":"repeat","prov":[{"page_no":1,"charspan":[0,6]}]},
                {"text":"overlap","prov":[{"page_no":1,"charspan":[0,7]},
                                         {"page_no":2,"charspan":[0,7]}]}
              ]}}}
            """, MediaType.APPLICATION_JSON));
    var parser = new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.extractWithLayout("report.pdf", "application/pdf", new byte[] {1}).layout().pageSpans())
        .isEqualTo(List.of());
    server.verify();
  }

  @Test
  void leavesPagesUnknownWhenMappingOffsetsWouldExceedTheWorkLimit() {
    String text = "a".repeat(20_000);
    String provenance = ("{\"page_no\":1,\"charspan\":[19998,19999]},").repeat(800);
    provenance = provenance.substring(0, provenance.length() - 1);
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"success","document":{"md_content":"%s",
              "json_content":{"pages":{"1":{},"2":{}},"texts":[
                {"text":"%s","prov":[%s]}
              ]}}}
            """.formatted(text, text, provenance), MediaType.APPLICATION_JSON));
    var parser = new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    var result = parser.extractWithLayout("report.pdf", "application/pdf", new byte[] {1});

    assertThat(result.markdown()).isEqualTo(text);
    assertThat(result.layout().physicalPages()).isEqualTo(2);
    assertThat(result.layout().pageSpans()).isEmpty();
    server.verify();
  }

  @Test
  void rejectsFailedAndEmptyDoclingResponses() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"failure","document":{"md_content":""}}
            """, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extract("broken.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("could not convert");
  }

  @ParameterizedTest
  @ValueSource(strings = {"partial_success", "failure", "pending", ""})
  void rejectsIncompleteConversionsEvenWhenTheyContainTextAndLayout(String status) {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("""
            {"status":"%s","document":{"md_content":"Partial OCR",
              "json_content":{"pages":{"1":{},"2":{}},"pictures":[],"tables":[]}}}
            """.formatted(status), MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("could not convert");
    server.verify();
  }

  @Test
  void rejectsMalformedStructuredConversionResponses() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess("{\"status\":\"success\",\"document\":", MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid response");
    server.verify();
  }

  @Test
  void acceptsStructuredConversionResponseAtTheByteLimit() {
    String document = "{\"status\":\"success\",\"document\":{\"md_content\":\"text\","
        + "\"json_content\":{\"pages\":{\"1\":{}},\"pictures\":[],\"tables\":[]}}}";
    String response = document + " ".repeat(DoclingDocumentParser.MAX_RESPONSE_BYTES - document.length());
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1}).layout())
        .isEqualTo(new DocumentLayout(1, 0, 0, List.of(), DocumentLayout.textHash("text")));
    server.verify();
  }

  @Test
  void rejectsOversizedStructuredConversionResponsesBeforeParsing() {
    String prefix = "{\"padding\":\"";
    String suffix = "\"}";
    String response = prefix + "x".repeat(DoclingDocumentParser.MAX_RESPONSE_BYTES
        - prefix.length() - suffix.length() + 1) + suffix;
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("response exceeded the size limit");
    server.verify();
  }

  @Test
  void reportsSanitizedDoclingRequestValidationDetails() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT)
            .contentType(MediaType.APPLICATION_JSON)
            .body("""
                {"detail":[{"type":"list_type","loc":["body","to_formats"],
                "msg":"Invalid input","input":"private document text"}]}
                """));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("HTTP 422")
        .hasMessageContaining("body.to_formats (list_type)")
        .hasMessageNotContaining("private document text");

    server.verify();
  }

  @Test
  void ignoresMalformedValidationDetailsWhilePreservingTheErrorBoundary() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT)
            .contentType(MediaType.APPLICATION_JSON)
            .body("""
                {"detail":[
                  {"type":"!bad","loc":["body"]},
                  {"type":"value_error","loc":[4]},
                  {"type":"valid_type","loc":"body"}
                ]}
                """));
    var parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("HTTP 422")
        .hasMessageContaining("4 (value_error)");
    server.verify();
  }

  @Test
  void validatesDocumentInputsBeforeCallingDocling() {
    var parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    for (int ignored = 0; ignored < 4; ignored++) expectHealthy();
    assertThatThrownBy(() -> parser.extract(null, "application/pdf", new byte[] {1}))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> parser.extract("../report.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", new byte[0]))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void enforcesExtractedTextLimit() {
    String tooLong = "x".repeat(DoclingDocumentParser.MAX_EXTRACTED_CHARACTERS + 1);
    String response = "{\"status\":\"success\",\"document\":{\"md_content\":\"" + tooLong + "\"}}";
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("2,500,000 character");
  }

  @Test
  void acceptsExtractedTextAtTheTwoAndAHalfMillionCharacterLimit() {
    String text = "x".repeat(DoclingDocumentParser.MAX_EXTRACTED_CHARACTERS);
    String response = "{\"status\":\"success\",\"document\":{\"md_content\":\"" + text + "\"}}";
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.extract("report.pdf", "application/pdf", new byte[] {1}))
        .hasSize(DoclingDocumentParser.MAX_EXTRACTED_CHARACTERS);
  }

  @Test
  void requiresDoclingToBeConfiguredBeforeExtraction() {
    DoclingDocumentParser parser =
        new DoclingDocumentParser("", builder.build(), JsonMapper.builder().build());

    assertThat(parser.available()).isFalse();
    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("unavailable");
  }

  @Test
  void allowsTheLongerCpuConversionTimeoutAndBoundsItsMaximum() {
    new DoclingDocumentParser("http://localhost:5001", 600_000, JsonMapper.builder().build());
    assertThatThrownBy(() -> new DoclingDocumentParser(
        "http://localhost:5001", 600_001, JsonMapper.builder().build()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("between 1000 and 600000 milliseconds");
  }

  @Test
  void reportsAvailableOnlyWhenDoclingHealthEndpointRespondsSuccessfully() {
    server.expect(requestTo("http://localhost:5001/health"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess());
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.available()).isTrue();
    server.verify();
  }

  @Test
  void reportsUnavailableWhenDoclingHealthEndpointFails() {
    server.expect(requestTo("http://localhost:5001/health"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThat(parser.available()).isFalse();
    server.verify();
  }

  @Test
  void rejectsInvalidServiceUrls() {
    assertThatThrownBy(() -> new DoclingDocumentParser(
        "http://user:password@localhost:5001", builder.build(), JsonMapper.builder().build()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("without credentials");
  }

  private void expectHealthy() {
    server.expect(requestTo("http://localhost:5001/health"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess());
  }

  @Test
  void reportsAConversionThatBreaksOffAsUnavailable() {
    expectHealthy();
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(request -> { throw new java.io.IOException("connection reset"); });
    var parser = new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extract("scan.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOfSatisfying(ResponseStatusException.class, failure ->
            assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
  }

  @Test
  void anUnconfiguredServiceIsNotAvailable() {
    assertThat(new DoclingDocumentParser(" ", 1_000, JsonMapper.builder().build()).available()).isFalse();
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({"A.PDF,application/pdf", "a.png,image/png", "a.jpeg,image/jpeg",
      "a.jpg,image/jpeg", "a.docx,application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      "a.pptx,application/vnd.openxmlformats-officedocument.presentationml.presentation",
      "a.xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "a.htm,text/html", "a.html,text/html"})
  void knowsTheMediaTypeOfEverySupportedFile(String filename, String mediaType) {
    assertThat(DoclingDocumentParser.mediaTypeFor(filename, false)).isEqualTo(mediaType);
  }

  @Test
  void goesByThePdfSignatureAndRefusesOtherFormats() {
    assertThat(DoclingDocumentParser.mediaTypeFor("scan.bin", true)).isEqualTo("application/pdf");
    assertThatThrownBy(() -> DoclingDocumentParser.mediaTypeFor("a.exe", false))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
