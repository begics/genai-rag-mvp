package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
  void rejectsFailedAndEmptyDoclingResponses() {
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

  @Test
  void reportsSanitizedDoclingRequestValidationDetails() {
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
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
  void enforcesExtractedTextLimit() {
    String tooLong = "x".repeat(DoclingDocumentParser.MAX_EXTRACTED_CHARACTERS + 1);
    String response = "{\"status\":\"success\",\"document\":{\"md_content\":\"" + tooLong + "\"}}";
    server.expect(requestTo("http://localhost:5001/v1/convert/file"))
        .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", builder.build(), JsonMapper.builder().build());

    assertThatThrownBy(() -> parser.extract("report.pdf", "application/pdf", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("5,000,000 character");
  }

  @Test
  void acceptsExtractedTextAtTheFiveMillionCharacterLimit() {
    String text = "x".repeat(DoclingDocumentParser.MAX_EXTRACTED_CHARACTERS);
    String response = "{\"status\":\"success\",\"document\":{\"md_content\":\"" + text + "\"}}";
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
        .hasMessageContaining("not configured");
  }

  @Test
  void allowsTheLongerCpuConversionTimeoutAndBoundsItsMaximum() {
    DoclingDocumentParser parser =
        new DoclingDocumentParser("http://localhost:5001", 600_000, JsonMapper.builder().build());

    assertThat(parser.available()).isTrue();
    assertThatThrownBy(() -> new DoclingDocumentParser(
        "http://localhost:5001", 600_001, JsonMapper.builder().build()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("between 1000 and 600000 milliseconds");
  }

  @Test
  void rejectsInvalidServiceUrls() {
    assertThatThrownBy(() -> new DoclingDocumentParser(
        "http://user:password@localhost:5001", builder.build(), JsonMapper.builder().build()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("without credentials");
  }
}
