package com.begics.rag.storage;

import com.begics.rag.domain.DocumentParser;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.observability.TraceOperations;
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
import software.amazon.awssdk.services.s3.model.S3Exception;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class S3DocumentReaderTest {
  private final S3Client s3 = mock(S3Client.class);
  private final SpeechTranscription transcription = mock(SpeechTranscription.class);
  private final FileMalwareScanner malwareScanner = mock(FileMalwareScanner.class);
  private final ExtractorClient extractor = mock(ExtractorClient.class);
  private final S3DocumentReader reader =
      new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, extractor);

  @Test
  void readsUtf8ObjectFromConfiguredBucketAndKey() {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream("hello RustFS".getBytes(StandardCharsets.UTF_8)));

    assertThat(reader.read("notes.txt")).isEqualTo("hello RustFS");
    verify(s3).getObject(GetObjectRequest.builder().bucket("rag-documents").key("notes.txt").build());
  }

  @Test
  void rejectsTextAboveTheConfiguredExtractionLimit() {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream("abcdef".getBytes(StandardCharsets.UTF_8)));
    var limited = new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, extractor,
        TraceOperations.noop(), new DocumentLimits(10, 2, 20, 100, 100, 5));

    assertThatThrownBy(() -> limited.read("notes.txt"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("5 character extraction limit")
        .hasMessageContaining("Split or shorten");
  }

  @Test
  void rejectsDoclingAndTranscriptionAboveTheConfiguredExtractionLimit() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf), stream(new byte[] {1}));
    when(extractor.extractWithLayout("report.pdf", "test-etag"))
        .thenReturn(new DocumentParser.Result("abcdef", null));
    when(transcription.available()).thenReturn(true);
    when(transcription.transcribe("clip.mp3", new byte[] {1})).thenReturn("abcdef");
    var limited = new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, extractor,
        TraceOperations.noop(), new DocumentLimits(10, 2, 20, 100, 100, 5));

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
    when(extractor.extractWithLayout("report.pdf", "test-etag"))
        .thenReturn(new DocumentParser.Result("# PDF text", null));
    when(extractor.extractWithLayout("uploads/workspace/scan.png", "test-etag"))
        .thenReturn(new DocumentParser.Result("# OCR text", null));

    assertThat(reader.read("report.pdf")).isEqualTo("# PDF text");
    assertThat(reader.read("uploads/workspace/scan.png")).isEqualTo("# OCR text");

    InOrder order = org.mockito.Mockito.inOrder(malwareScanner, extractor);
    order.verify(malwareScanner).scan(pdf);
    order.verify(extractor).extractWithLayout("report.pdf", "test-etag");
    order.verify(malwareScanner).scan(image);
    order.verify(extractor).extractWithLayout("uploads/workspace/scan.png", "test-etag");
  }

  @Test
  void sendsOfficeDocumentsThroughDocling() {
    byte[] content = new byte[] {'P', 'K', 3, 4, 0};
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(content));
    when(extractor.extractWithLayout("uploads/workspace/brief.docx", "test-etag"))
        .thenReturn(new DocumentParser.Result("# Extracted heading\nOffice document text", null));

    assertThat(reader.read("uploads/workspace/brief.docx"))
        .isEqualTo("# Extracted heading\nOffice document text");
  }

  @Test
  void sendsBooksAndWebPagesToTheExtractor() {
    for (String key : new String[] {"u/w/novel.epub", "u/w/hours.rtf", "u/w/page.html", "u/w/page.HTM"}) {
      when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream("<p>x</p>".getBytes(StandardCharsets.UTF_8)));
      when(extractor.extractWithLayout(key, "test-etag")).thenReturn(new DocumentParser.Result("# " + key, null));

      assertThat(reader.read(key)).as(key).isEqualTo("# " + key);
    }
  }

  @Test
  void indexesJsonAsIndentedTextSoEachValueSitsOnItsOwnLine() {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(
        "{\"clinic\":\"Lac\",\"hours\":{\"open\":8,\"close\":18},\"city\":\"Zürich\"}"
            .getBytes(StandardCharsets.UTF_8)));

    String text = reader.read("u/w/facts.json");

    assertThat(text).contains("\"clinic\" : \"Lac\"").contains("\"close\" : 18").contains("Zürich")
        .contains("\n");
    verifyNoInteractions(extractor);
  }

  @Test
  void rejectsJsonThatNoLongerParses() {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream("{\"clinic\":".getBytes(StandardCharsets.UTF_8)));

    assertThatThrownBy(() -> reader.read("u/w/facts.json"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT));
  }

  @Test
  void delegatesExtractionOfTheScannedVersionToTheExtractorAfterMalwareScan() {
    byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
    ExtractorClient extractor = mock(ExtractorClient.class);
    when(extractor.extractWithLayout("uploads/w/report.pdf", "\"v1\""))
        .thenReturn(new DocumentParser.Result("# Report", null));
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
        GetObjectResponse.builder().eTag("\"v1\"").build(),
        AbortableInputStream.create(new ByteArrayInputStream(pdf))));
    S3DocumentReader delegating =
        new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, extractor);

    assertThat(delegating.read("uploads/w/report.pdf")).isEqualTo("# Report");

    InOrder order = org.mockito.Mockito.inOrder(malwareScanner, extractor);
    order.verify(malwareScanner).scan(pdf);
    order.verify(extractor).extractWithLayout("uploads/w/report.pdf", "\"v1\"");
  }

  @Test
  void neverCallsTheExtractorForADocumentThatFailsTheMalwareScan() {
    ExtractorClient extractor = mock(ExtractorClient.class);
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenReturn(stream("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
    org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Malware detected"))
        .when(malwareScanner).scan(any());
    S3DocumentReader delegating =
        new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, extractor);

    assertThatThrownBy(() -> delegating.read("uploads/w/report.pdf")).isInstanceOf(ResponseStatusException.class);
    verify(extractor, org.mockito.Mockito.never()).extractWithLayout(any(), any());
  }

  @Test
  void rejectsDelegationWhenTheScannedObjectHasNoVersion() {
    byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
    ExtractorClient extractor = mock(ExtractorClient.class);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
        GetObjectResponse.builder().build(), AbortableInputStream.create(new ByteArrayInputStream(pdf))));
    S3DocumentReader delegating =
        new S3DocumentReader(s3, "rag-documents", transcription, malwareScanner, extractor);

    assertThatThrownBy(() -> delegating.read("report.pdf"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
          assertThat(error.getReason()).contains("pin scanned object");
        });
    verify(malwareScanner).scan(pdf);
    verify(extractor, org.mockito.Mockito.never()).extractWithLayout(any(), any());
  }

  @Test
  void sendsImagesThroughTheRequiredExtractorAfterMalwareScan() throws IOException {
    byte[] image = png();
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(image));
    when(extractor.extractWithLayout("photo.png", "test-etag"))
        .thenReturn(new DocumentParser.Result("OCR text", null));

    assertThat(reader.read("photo.png")).isEqualTo("OCR text");

    InOrder order = org.mockito.Mockito.inOrder(malwareScanner, extractor);
    order.verify(malwareScanner).scan(image);
    order.verify(extractor).extractWithLayout("photo.png", "test-etag");
  }

  @Test
  void rejectsDoclingResultsAboveTheExtractionCharacterLimit() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf));
    when(extractor.extractWithLayout("large.pdf", "test-etag"))
        .thenReturn(new DocumentParser.Result("a".repeat(S3DocumentReader.MAX_EXTRACTED_CHARACTERS + 1), null));

    assertThatThrownBy(() -> reader.read("large.pdf"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
  }

  @Test
  void acceptsDoclingResultsAtTheExtractionCharacterLimit() {
    byte[] pdf = "%PDF-1.7 fixture".getBytes(StandardCharsets.US_ASCII);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pdf));
    when(extractor.extractWithLayout("large.pdf", "test-etag"))
        .thenReturn(new DocumentParser.Result("a".repeat(S3DocumentReader.MAX_EXTRACTED_CHARACTERS), null));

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
        .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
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
        .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
  }

  @Test
  void rejectsOversizedObjectsBeforeCreatingAnIndexingJob() {
    when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(
        HeadObjectResponse.builder().contentLength(50L * 1024 * 1024 + 1).build());

    assertThatThrownBy(() -> reader.validateIndexableSize("large.txt"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Only files up to 50 MiB can be indexed")
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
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
        HttpStatus.UNPROCESSABLE_CONTENT, "Antivirus detected malware; indexing is blocked"))
        .when(malwareScanner).scan(pdf);

    assertThatThrownBy(() -> reader.read("report.pdf"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
    verify(extractor, org.mockito.Mockito.never()).extractWithLayout(any(), any());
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

  @Test
  void mapsAMissingObjectToNotFoundWhenValidatingTheIndexingSize() {
    when(s3.headObject(any(HeadObjectRequest.class)))
        .thenThrow(NoSuchKeyException.builder().message("missing").build());
    assertThatThrownBy(() -> reader.validateIndexableSize("gone.txt"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

    when(s3.headObject(any(HeadObjectRequest.class)))
        .thenThrow(S3Exception.builder().statusCode(404).message("not found").build());
    assertThatThrownBy(() -> reader.validateIndexableSize("gone.txt"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
  }

  @Test
  void rethrowsOtherStorageFailuresWhenValidatingTheIndexingSize() {
    when(s3.headObject(any(HeadObjectRequest.class)))
        .thenThrow(S3Exception.builder().statusCode(500).message("storage down").build());

    assertThatThrownBy(() -> reader.validateIndexableSize("a.txt")).isInstanceOf(S3Exception.class);
  }

  @Test
  void rejectsUploadsThatAreNotReadablePngOrJpegImages() throws IOException {
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenReturn(stream("this is not an image".getBytes(StandardCharsets.UTF_8)));
    assertThatThrownBy(() -> reader.read("fake.png"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(error.getReason()).isEqualTo("Upload must be a readable PNG or JPEG image");
        });

    ByteArrayOutputStream gif = new ByteArrayOutputStream();
    assertThat(ImageIO.write(
        new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB), "gif", gif)).isTrue();
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(gif.toByteArray()));
    assertThatThrownBy(() -> reader.read("disguised.png"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    verify(extractor, never()).extractWithLayout(any(), any());
  }

  @Test
  void rejectsImagesAboveTheMegapixelLimitWithoutDecodingThem() throws IOException {
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(pngHeader(6_000, 4_000)));

    assertThatThrownBy(() -> reader.read("huge.png"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
          assertThat(error.getReason()).isEqualTo("Image exceeds the 20-megapixel processing limit");
        });
    verify(extractor, never()).extractWithLayout(any(), any());
  }

  /** A PNG signature and IHDR chunk only: enough for the reader to report the declared size. */
  private static byte[] pngHeader(int width, int height) throws IOException {
    ByteArrayOutputStream chunk = new ByteArrayOutputStream();
    java.io.DataOutputStream data = new java.io.DataOutputStream(chunk);
    data.writeBytes("IHDR");
    data.writeInt(width);
    data.writeInt(height);
    data.write(new byte[] {8, 2, 0, 0, 0});
    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
    crc.update(chunk.toByteArray());
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    java.io.DataOutputStream out = new java.io.DataOutputStream(file);
    out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
    out.writeInt(13);
    out.write(chunk.toByteArray());
    out.writeInt((int) crc.getValue());
    return file.toByteArray();
  }

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(
        GetObjectResponse.builder().eTag("test-etag").build(),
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
