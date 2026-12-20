package com.begics.extractor.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.domain.DocumentParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

class ExtractionServiceTest {
  private S3Client s3;
  private DocumentParser parser;
  private ExtractionService service;

  @BeforeEach
  void setUp() {
    s3 = mock(S3Client.class);
    parser = mock(DocumentParser.class);
    org.mockito.Mockito.doCallRealMethod().when(parser).extractWithLayout(any(), any(), any());
    service = new ExtractionService(s3, parser, "rag-documents", "extracted", 2);
  }

  @Test
  void convertsStoredObjectAndWritesMarkdownUnderOutputPrefix() throws IOException {
    byte[] pdf = "%PDF-1.7 body".getBytes(StandardCharsets.US_ASCII);
    stubObject("workspaces/w1/report.pdf", pdf);
    when(parser.extract("report.pdf", "application/pdf", pdf)).thenReturn("# Report");

    ExtractionResult result = service.extract("workspaces/w1/report.pdf");

    assertThat(result).isEqualTo(new ExtractionResult(
        "workspaces/w1/report.pdf", "extracted/workspaces/w1/report.pdf.md", 8, "# Report"));
    ArgumentCaptor<PutObjectRequest> put = ArgumentCaptor.forClass(PutObjectRequest.class);
    ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
    verify(s3).putObject(put.capture(), body.capture());
    assertThat(put.getValue().bucket()).isEqualTo("rag-documents");
    assertThat(put.getValue().key()).isEqualTo("extracted/workspaces/w1/report.pdf.md");
    try (InputStream stream = body.getValue().contentStreamProvider().newStream()) {
      assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("# Report");
    }
  }

  @Test
  void detectsPdfBySignatureAndSanitizesFilename() {
    byte[] pdf = "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
    stubObject("in/scan$1", pdf);
    when(parser.extract("scan_1", "application/pdf", pdf)).thenReturn("text");

    assertThat(service.extract("in/scan$1").outputKey()).isEqualTo("extracted/in/scan$1.md");
  }

  @Test
  void rejectsUnsupportedFormatsWith415() {
    stubObject("notes.txt", "hello".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> service.extract("notes.txt"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    verify(parser, never()).extract(any(), any(), any());
  }

  @Test
  void mapsMissingObjectsTo404() {
    when(s3.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
    assertStatus("missing.pdf", HttpStatus.NOT_FOUND);
  }

  @Test
  void mapsHead404AndStorageFailures() {
    when(s3.headObject(any(HeadObjectRequest.class)))
        .thenThrow(S3Exception.builder().statusCode(404).build())
        .thenThrow(S3Exception.builder().statusCode(500).build());
    assertStatus("a.pdf", HttpStatus.NOT_FOUND);
    assertStatus("a.pdf", HttpStatus.BAD_GATEWAY);
  }

  @Test
  void rejectsOversizedAndEmptyObjects() {
    when(s3.headObject(any(HeadObjectRequest.class)))
        .thenReturn(HeadObjectResponse.builder().contentLength(ExtractionService.MAX_OBJECT_BYTES + 1).build());
    assertStatus("big.pdf", HttpStatus.CONTENT_TOO_LARGE);

    stubObject("empty.pdf", new byte[0]);
    assertStatus("empty.pdf", HttpStatus.UNPROCESSABLE_CONTENT);
  }

  @Test
  void mapsReadAndWriteFailuresToBadGateway() {
    when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().contentLength(3L).build());
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(S3Exception.builder().statusCode(500).build());
    assertStatus("a.pdf", HttpStatus.BAD_GATEWAY);

    byte[] pdf = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    stubObject("b.pdf", pdf);
    when(parser.extract(any(), any(), any())).thenReturn("md");
    when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .thenThrow(S3Exception.builder().statusCode(500).build());
    assertStatus("b.pdf", HttpStatus.BAD_GATEWAY);
  }

  @Test
  void rejectsKeysWhoseOutputKeyExceedsS3Limit() {
    assertThatThrownBy(() -> service.extract("a".repeat(1020) + ".pdf"))
        .isInstanceOf(IllegalArgumentException.class);
    verify(s3, never()).headObject(any(HeadObjectRequest.class));
  }

  @Test
  void rejectsWorkBeyondTheConcurrencyLimitAndReleasesPermits() throws Exception {
    ExtractionService single = new ExtractionService(s3, parser, "rag-documents", "extracted", 1);
    byte[] pdf = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    stubObject("a.pdf", pdf);
    stubObject("b.pdf", pdf);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(parser.extract(eq("a.pdf"), any(), any())).thenAnswer(invocation -> {
      entered.countDown();
      release.await(5, TimeUnit.SECONDS);
      return "a";
    });
    when(parser.extract(eq("b.pdf"), any(), any())).thenReturn("b");
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<ExtractionResult> first = executor.submit(() -> single.extract("a.pdf"));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(() -> single.extract("b.pdf"))
          .isInstanceOfSatisfying(ResponseStatusException.class,
              e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
      release.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS).markdown()).isEqualTo("a");
    }
    assertThat(single.extract("b.pdf").markdown()).isEqualTo("b");
  }

  @Test
  void refusesToReExtractOutputObjects() {
    assertThatThrownBy(() -> service.extract("extracted/a.pdf.md")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void validatesConfigurationAndFilenames() {
    assertThatThrownBy(() -> new ExtractionService(s3, parser, " ", "x/", 2)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExtractionService(s3, parser, "b", "/abs", 2)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExtractionService(s3, parser, "b", "a/../b", 2)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExtractionService(s3, parser, "b", null, 2)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExtractionService(s3, parser, "b", "x/", 0)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ExtractionService.filenameFor("dir/")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ExtractionService.filenameFor("dir/..")).isInstanceOf(IllegalArgumentException.class);
    assertThat(ExtractionService.filenameFor("x/" + "a".repeat(300) + ".docx")).hasSize(255).endsWith(".docx");
    assertThat(ExtractionService.filenameFor("a".repeat(300))).hasSize(255);
  }

  @Test
  void mapsSupportedExtensions() {
    assertThat(ExtractionService.mediaTypeFor("a.PNG", false)).isEqualTo("image/png");
    assertThat(ExtractionService.mediaTypeFor("a.jpg", false)).isEqualTo("image/jpeg");
    assertThat(ExtractionService.mediaTypeFor("a.jpeg", false)).isEqualTo("image/jpeg");
    assertThat(ExtractionService.mediaTypeFor("a.docx", false)).endsWith("wordprocessingml.document");
    assertThat(ExtractionService.mediaTypeFor("a.pptx", false)).endsWith("presentationml.presentation");
    assertThat(ExtractionService.mediaTypeFor("a.xlsx", false)).endsWith("spreadsheetml.sheet");
    assertThat(ExtractionService.mediaTypeFor("a.html", false)).isEqualTo("text/html");
    assertThat(ExtractionService.mediaTypeFor("a.HTM", false)).isEqualTo("text/html");
    assertThat(ExtractionService.startsWithPdfSignature(new byte[] {1})).isFalse();
  }

  @Test
  void returnsMarkdownWithoutStoringItWhenStoreIsOff() {
    byte[] pdf = "%PDF-1.7 body".getBytes(StandardCharsets.US_ASCII);
    when(s3.headObject(any(HeadObjectRequest.class)))
        .thenReturn(HeadObjectResponse.builder().contentLength((long) pdf.length).build());
    when(s3.getObject(eq(GetObjectRequest.builder().bucket("rag-documents").key("a.pdf").ifMatch("\"v1\"").build())))
        .thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().build(),
            AbortableInputStream.create(new ByteArrayInputStream(pdf))));
    when(parser.extract("a.pdf", "application/pdf", pdf)).thenReturn("# A");

    assertThat(service.extract("a.pdf", false, "\"v1\"")).isEqualTo(new ExtractionResult("a.pdf", null, 3, "# A"));
    verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
  }

  @Test
  void reportsAConflictWhenTheObjectChangedSinceItWasScanned() {
    when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().contentLength(3L).build());
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(S3Exception.builder().statusCode(412).build());

    assertThatThrownBy(() -> service.extract("a.pdf", false, "\"old\""))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    verify(parser, never()).extract(any(), any(), any());
  }

  private void assertStatus(String key, HttpStatus status) {
    assertThatThrownBy(() -> service.extract(key))
        .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(status));
  }

  @Test
  void anEpubIsSentToDoclingAsOneHtmlDocument() throws IOException {
    byte[] epub = BookFormatsTest.epub(BookFormatsTest.book(), true);
    stubObject("w/novel.epub", epub);
    ArgumentCaptor<byte[]> html = ArgumentCaptor.forClass(byte[].class);
    when(parser.extract(eq("novel.html"), eq("text/html"), html.capture())).thenReturn("# Chapter one");

    ExtractionResult result = service.extract("w/novel.epub", false, null);

    assertThat(result.markdown()).isEqualTo("# Chapter one");
    assertThat(new String(html.getValue(), StandardCharsets.UTF_8)).contains("The clinic opens at eight.");
  }

  @Test
  void rtfIsReadWithoutDocling() {
    byte[] rtf = "{\\rtf1\\ansi Opening hours\\par}".getBytes(StandardCharsets.US_ASCII);
    stubObject("w/hours.rtf", rtf);

    ExtractionResult result = service.extract("w/hours.rtf", false, null);

    assertThat(result.markdown()).contains("Opening hours");
    verify(parser, never()).extract(any(), any(), any());
  }

  @Test
  void anUnreadableBookIsUnprocessable() {
    stubObject("w/broken.epub", "PK not really".getBytes(StandardCharsets.US_ASCII));
    stubObject("w/broken.rtf", "plain".getBytes(StandardCharsets.US_ASCII));

    assertThatThrownBy(() -> service.extract("w/broken.epub", false, null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT));
    assertThatThrownBy(() -> service.extract("w/broken.rtf", false, null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT));
  }

  private void stubObject(String key, byte[] content) {
    when(s3.headObject(eq(HeadObjectRequest.builder().bucket("rag-documents").key(key).build())))
        .thenReturn(HeadObjectResponse.builder().contentLength((long) content.length).build());
    when(s3.getObject(eq(GetObjectRequest.builder().bucket("rag-documents").key(key).build())))
        .thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().build(),
            AbortableInputStream.create(new ByteArrayInputStream(content))));
  }
}
