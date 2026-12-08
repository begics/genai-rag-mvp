package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.domain.DocumentParser;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.observability.TraceOperations;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

class S3DocumentReaderTest {
  private final S3Client s3 = mock(S3Client.class);
  private final SpeechTranscription transcription = mock(SpeechTranscription.class);
  private final FileMalwareScanner malwareScanner = mock(FileMalwareScanner.class);
  private final DocumentParser documentParser = mock(DocumentParser.class);
  {
    org.mockito.Mockito.doCallRealMethod().when(documentParser).extractWithLayout(any(), any(), any());
  }
  private final S3DocumentReader reader =
      new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, documentParser);

  @Test
  void readsUtf8ObjectFromConfiguredBucketAndKey() {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream("hello RustFS".getBytes(StandardCharsets.UTF_8)));

    assertThat(reader.read("notes.txt")).isEqualTo("hello RustFS");
    verify(s3).getObject(GetObjectRequest.builder().bucket("rag-documents").key("notes.txt").build());
  }

  @Test
  void rejectsTextAboveTheConfiguredExtractionLimit() {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream("abcdef".getBytes(StandardCharsets.UTF_8)));
    var limited = new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, documentParser,
        null, TraceOperations.noop(), new DocumentLimits(10, 2, 20, 100, 100, 5));

    assertThatThrownBy(() -> limited.read("notes.txt"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("5 character extraction limit")
        .hasMessageContaining("Split or shorten");
  }

  @Test
  void rejectsDoclingAndTranscriptionAboveTheConfiguredExtractionLimit() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf), stream(new byte[] {1}));
    when(documentParser.available()).thenReturn(true);
    when(documentParser.extract("report.pdf", "application/pdf", pdf)).thenReturn("abcdef");
    when(transcription.available()).thenReturn(true);
    when(transcription.transcribe("clip.mp3", new byte[] {1})).thenReturn("abcdef");
    var limited = new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, documentParser,
        null, TraceOperations.noop(), new DocumentLimits(10, 2, 20, 100, 100, 5));

    assertThatThrownBy(() -> limited.read("report.pdf")).hasMessageContaining("5 character extraction limit");
    assertThatThrownBy(() -> limited.read("clip.mp3")).hasMessageContaining("5 character extraction limit");
  }

  @Test
  void sendsPdfAndScannedImagesThroughDoclingAfterMalwareScan() throws IOException {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    byte[] image = png();
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenReturn(stream(pdf))
        .thenReturn(stream(image));
    when(documentParser.available()).thenReturn(true);
    when(documentParser.extract("report.pdf", "application/pdf", pdf)).thenReturn("# PDF text");
    when(documentParser.extract("scan.png", "image/png", image)).thenReturn("# OCR text");

    assertThat(reader.read("report.pdf")).isEqualTo("# PDF text");
    assertThat(reader.read("uploads/workspace/scan.png")).isEqualTo("# OCR text");

    InOrder order = org.mockito.Mockito.inOrder(malwareScanner, documentParser);
    order.verify(malwareScanner).scan(pdf);
    order.verify(documentParser).available();
    order.verify(documentParser).extract("report.pdf", "application/pdf", pdf);
    order.verify(malwareScanner).scan(image);
    order.verify(documentParser).available();
    order.verify(documentParser).extract("scan.png", "image/png", image);
  }

  @Test
  void sendsOfficeDocumentsThroughDocling() {
    byte[] content = new byte[] {'P', 'K', 3, 4, 0};
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(content));
    when(documentParser.available()).thenReturn(true);
    when(documentParser.extract(
        "brief.docx",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        content)).thenReturn("# Extracted heading\nOffice document text");

    assertThat(reader.read("uploads/workspace/brief.docx"))
        .isEqualTo("# Extracted heading\nOffice document text");
  }

  @Test
  void delegatesExtractionOfTheScannedVersionToTheExtractorWhenItIsConfigured() {
    byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
    ExtractorClient extractor = mock(ExtractorClient.class);
    when(extractor.configured()).thenReturn(true);
    when(extractor.extractWithLayout("uploads/w/report.pdf", "\"v1\""))
        .thenReturn(new DocumentParser.Result("# Report", null));
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
        GetObjectResponse.builder().eTag("\"v1\"").build(),
        AbortableInputStream.create(new ByteArrayInputStream(pdf))));
    S3DocumentReader delegating =
        new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, documentParser, extractor);

    assertThat(delegating.read("uploads/w/report.pdf")).isEqualTo("# Report");

    InOrder order = org.mockito.Mockito.inOrder(malwareScanner, extractor);
    order.verify(malwareScanner).scan(pdf);
    order.verify(extractor).extractWithLayout("uploads/w/report.pdf", "\"v1\"");
    org.mockito.Mockito.verifyNoInteractions(documentParser);
  }

  @Test
  void neverCallsTheExtractorForADocumentThatFailsTheMalwareScan() {
    ExtractorClient extractor = mock(ExtractorClient.class);
    when(extractor.configured()).thenReturn(true);
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenReturn(stream("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
    org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Malware detected"))
        .when(malwareScanner).scan(any());
    S3DocumentReader delegating =
        new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, documentParser, extractor);

    assertThatThrownBy(() -> delegating.read("uploads/w/report.pdf")).isInstanceOf(ResponseStatusException.class);
    verify(extractor, org.mockito.Mockito.never()).extractWithLayout(any(), any());
  }

  @Test
  void rejectsDelegationWhenTheScannedObjectHasNoVersion() {
    byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
    ExtractorClient extractor = mock(ExtractorClient.class);
    when(extractor.configured()).thenReturn(true);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf));
    S3DocumentReader delegating =
        new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, documentParser, extractor);

    assertThatThrownBy(() -> delegating.read("report.pdf"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
          assertThat(error.getReason()).contains("pin scanned object");
        });
    verify(malwareScanner).scan(pdf);
    verify(extractor, org.mockito.Mockito.never()).extractWithLayout(any(), any());
  }

  @Test
  void failsClearlyWhenDoclingIsNotConfigured() throws IOException {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(png()));

    assertThatThrownBy(() -> reader.read("photo.png"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("requires the local Docling service")
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    verify(malwareScanner).scan(any(byte[].class));
    verify(documentParser).available();
    org.mockito.Mockito.verifyNoMoreInteractions(documentParser);
  }

  @Test
  void rejectsDoclingResultsAboveTheExtractionCharacterLimit() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf));
    when(documentParser.available()).thenReturn(true);
    when(documentParser.extract("large.pdf", "application/pdf", pdf))
        .thenReturn("a".repeat(S3DocumentReader.MAX_EXTRACTED_CHARACTERS + 1));

    assertThatThrownBy(() -> reader.read("large.pdf"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
  }

  @Test
  void acceptsDoclingResultsAtTheExtractionCharacterLimit() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf));
    when(documentParser.available()).thenReturn(true);
    when(documentParser.extract("large.pdf", "application/pdf", pdf))
        .thenReturn("a".repeat(S3DocumentReader.MAX_EXTRACTED_CHARACTERS));

    assertThat(reader.read("large.pdf")).hasSize(2_500_000);
  }

  @Test
  void rejectsObjectsDeclaredOversizedWithoutReadingTheBody() throws IOException {
    java.io.InputStream body = mock(java.io.InputStream.class);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
        GetObjectResponse.builder().contentLength(S3DocumentReader.MAX_INDEX_DOCUMENT_BYTES + 1L).build(),
        AbortableInputStream.create(body)));

    assertThatThrownBy(() -> reader.read("large.pdf"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
    verify(body, org.mockito.Mockito.never()).read(any(byte[].class), org.mockito.ArgumentMatchers.anyInt(),
        org.mockito.ArgumentMatchers.anyInt());
  }

  @Test
  void rejectsOversizedObjects() {
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenReturn(stream(new byte[S3DocumentReader.MAX_INDEX_DOCUMENT_BYTES + 1]));

    assertThatThrownBy(() -> reader.read("large.txt"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
  }

  @Test
  void rejectsOversizedObjectsBeforeCreatingAnIndexingJob() {
    when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(
        HeadObjectResponse.builder().contentLength(50L * 1024 * 1024 + 1).build());

    assertThatThrownBy(() -> reader.validateIndexableSize("large.txt"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Only files up to 50 MiB can be indexed")
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
  }

  @Test
  void acceptsObjectsAtTheIndexingLimitBeforeCreatingAnIndexingJob() {
    when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(
        HeadObjectResponse.builder().contentLength(50L * 1024 * 1024).build());

    reader.validateIndexableSize("limit.txt");

    verify(s3).headObject(HeadObjectRequest.builder().bucket("rag-documents").key("limit.txt").build());
  }

  @Test
  void transcribesSupportedAudioObjects() {
    byte[] audio = "ID3 audio".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(audio));
    when(transcription.available()).thenReturn(true);
    when(transcription.transcribe("talk.mp3", audio)).thenReturn("Searchable speech transcript");

    assertThat(reader.read("uploads/workspace/talk.mp3")).isEqualTo("Searchable speech transcript");
    InOrder order = org.mockito.Mockito.inOrder(malwareScanner, transcription);
    order.verify(malwareScanner).scan(audio);
    order.verify(transcription).transcribe("talk.mp3", audio);
  }

  @Test
  void blocksDetectedMalwareBeforeDocumentExtraction() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf));
    org.mockito.Mockito.doThrow(new ResponseStatusException(
        HttpStatus.UNPROCESSABLE_ENTITY, "Antivirus detected malware; indexing is blocked"))
        .when(malwareScanner).scan(pdf);

    assertThatThrownBy(() -> reader.read("report.pdf"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
    org.mockito.Mockito.verifyNoInteractions(documentParser);
  }

  @Test
  void reportsMissingObjectsAsNotFound() {
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenThrow(NoSuchKeyException.builder().message("missing").build());

    assertThatThrownBy(() -> reader.read("missing.txt"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(
        GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(bytes)));
  }

  private static byte[] png() throws IOException {
    try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      assertThat(ImageIO.write(
          new java.awt.image.BufferedImage(32, 32, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", output))
          .isTrue();
      return output.toByteArray();
    }
  }
}
