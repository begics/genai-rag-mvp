package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.UploadedObjectStore;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Magic-number validation per file type, unreadable uploads and relative-path hardening. */
@Tag("negative")
class DocumentUploadSignatureTest {
  private static final UUID WORKSPACE = UUID.fromString("9b8a7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
  private static final String SUBJECT = "uploader";

  private final S3ObjectWriter objectWriter = mock(S3ObjectWriter.class);
  private final UploadedObjectStore uploadedObjects = mock(UploadedObjectStore.class);
  private final StorageQuotaService storageQuota = mock(StorageQuotaService.class);
  private final SpeechTranscription transcription = mock(SpeechTranscription.class);
  private final DocumentUploadService service = new DocumentUploadService(
      objectWriter, uploadedObjects, storageQuota, transcription, TransactionOperations.withoutTransaction());

  private static byte[] padded(byte[] prefix, int length) {
    byte[] bytes = new byte[Math.max(length, prefix.length)];
    System.arraycopy(prefix, 0, bytes, 0, prefix.length);
    return bytes;
  }

  private static byte[] ascii(String value) {
    return value.getBytes(StandardCharsets.US_ASCII);
  }

  private static byte[] withAscii(int length, int offset, String value) {
    byte[] bytes = new byte[length];
    System.arraycopy(ascii(value), 0, bytes, offset, value.length());
    return bytes;
  }

  private static final byte[] WMA_GUID = {
      0x30, 0x26, (byte) 0xb2, 0x75, (byte) 0x8e, 0x66, (byte) 0xcf, 0x11,
      (byte) 0xa6, (byte) 0xd9, 0x00, (byte) 0xaa, 0x00, 0x62, (byte) 0xce, 0x6c};

  private Map<String, byte[]> validSignatures() {
    byte[] wav = withAscii(12, 0, "RIFF");
    System.arraycopy(ascii("WAVE"), 0, wav, 8, 4);
    return Map.ofEntries(
        Map.entry("clip.mp4", withAscii(12, 4, "ftyp")),
        Map.entry("voice.m4a", withAscii(12, 4, "ftyp")),
        Map.entry("clip.webm", new byte[] {0x1a, 0x45, (byte) 0xdf, (byte) 0xa3, 0}),
        Map.entry("sound.wav", wav),
        Map.entry("sound.ogg", withAscii(8, 0, "OggS")),
        Map.entry("sound.opus", withAscii(8, 0, "OggS")),
        Map.entry("sound.wma", padded(WMA_GUID, 16)),
        Map.entry("sound.flac", withAscii(8, 0, "fLaC")),
        Map.entry("tagged.mp3", withAscii(8, 0, "ID3")),
        Map.entry("raw.mp3", new byte[] {(byte) 0xff, (byte) 0xfb, 0, 0}),
        Map.entry("stream.aac", new byte[] {(byte) 0xff, (byte) 0xf1, 0, 0}));
  }

  @Test
  void acceptsTheMagicNumberOfEveryAudioAndVideoType() {
    validSignatures().forEach((filename, content) -> {
      var file = new MockMultipartFile("file", filename, "application/octet-stream", content);

      var uploaded = service.upload(file, WORKSPACE, SUBJECT);

      assertThat(uploaded.filename()).as(filename).isEqualTo(filename);
      assertThat(uploaded.indexable()).as(filename).isFalse();
    });
  }

  @Test
  void rejectsAudioAndVideoWhoseContentHasTheWrongMagicNumber() {
    byte[] wrong = new byte[16];
    byte[] almostWav = withAscii(12, 0, "RIFF");
    for (String filename : List.of("a.mp4", "a.m4a", "a.webm", "a.wav", "a.ogg", "a.opus", "a.wma",
        "a.flac", "a.mp3", "a.aac", "a.pdf", "a.png", "a.jpg", "a.docx")) {
      assertThatThrownBy(() -> service.upload(
          new MockMultipartFile("file", filename, "application/octet-stream", wrong), WORKSPACE, SUBJECT))
          .as(filename)
          .isInstanceOfSatisfying(ResponseStatusException.class,
              error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
    assertThatThrownBy(() -> service.upload(
        new MockMultipartFile("file", "a.wav", "application/octet-stream", almostWav), WORKSPACE, SUBJECT))
        .isInstanceOf(ResponseStatusException.class);
    verifyNoInteractions(objectWriter);
  }

  @Test
  void rejectsContentTooShortToCarryItsMagicNumber() {
    for (String filename : List.of("a.pdf", "a.png", "a.jpg", "a.docx", "a.mp4", "a.wav", "a.mp3", "a.aac")) {
      assertThatThrownBy(() -> service.upload(
          new MockMultipartFile("file", filename, "application/octet-stream", new byte[] {1}),
          WORKSPACE, SUBJECT))
          .as(filename)
          .isInstanceOf(ResponseStatusException.class);
    }
    verifyNoInteractions(objectWriter);
  }

  @Test
  void acceptsEveryZipSignatureForOfficeDocuments() {
    for (byte[] signature : List.of(
        new byte[] {'P', 'K', 3, 4}, new byte[] {'P', 'K', 5, 6}, new byte[] {'P', 'K', 7, 8})) {
      service.upload(new MockMultipartFile("file", "a.docx", "application/octet-stream", signature),
          WORKSPACE, SUBJECT);
    }
    assertThatThrownBy(() -> service.upload(
        new MockMultipartFile("file", "a.docx", "application/octet-stream", new byte[] {'P', 'K', 9, 9}),
        WORKSPACE, SUBJECT)).isInstanceOf(ResponseStatusException.class);
  }

  @Test
  void rejectsTextThatIsNotValidUtf8() {
    var file = new MockMultipartFile("file", "a.txt", "text/plain", new byte[] {(byte) 0xc3, 0x28});

    assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
  }

  private static MultipartFile unreadableAfter(int readableOpens) throws IOException {
    MultipartFile file = mock(MultipartFile.class);
    when(file.isEmpty()).thenReturn(false);
    when(file.getSize()).thenReturn(4L);
    when(file.getOriginalFilename()).thenReturn("a.txt");
    var stubbing = when(file.getInputStream());
    for (int i = 0; i < readableOpens; i++) {
      stubbing = stubbing.thenReturn(new ByteArrayInputStream("text".getBytes(StandardCharsets.UTF_8)));
    }
    stubbing.thenThrow(new IOException("disk gone"));
    return file;
  }

  @Test
  void reportsAnUploadThatCannotBeInspected() throws IOException {
    assertThatThrownBy(() -> service.upload(unreadableAfter(0), WORKSPACE, SUBJECT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Failed to inspect uploaded file");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void reportsAnUploadThatCannotBeFingerprinted() throws IOException {
    assertThatThrownBy(() -> service.upload(unreadableAfter(1), WORKSPACE, SUBJECT, null, "idempotency-key-1"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Failed to fingerprint uploaded file");
    verifyNoInteractions(objectWriter);
  }

  private void assertRejectedPath(String relativePath, String filename) {
    var file = new MockMultipartFile("file", filename, "text/plain", "text".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT, relativePath))
        .as(relativePath)
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
  }

  @Test
  void rejectsUnsafeOrMismatchedRelativePaths() {
    assertRejectedPath("/absolute/a.txt", "a.txt");
    assertRejectedPath("dir/a\u0007.txt", "a.txt");
    assertRejectedPath("d/".repeat(1_100) + "a.txt", "a.txt");
    assertRejectedPath("dir//a.txt", "a.txt");
    assertRejectedPath("dir/./a.txt", "a.txt");
    assertRejectedPath("dir/.../a.txt", "a.txt");
    assertRejectedPath("dir/other.txt", "a.txt");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void keepsTheFilenameWhenTheRelativePathIsBlankOrASingleSegment() {
    var file = new MockMultipartFile("file", "a.txt", "text/plain", "text".getBytes(StandardCharsets.UTF_8));

    assertThat(service.upload(file, WORKSPACE, SUBJECT, "  ").key()).endsWith("/a.txt");
    assertThat(service.upload(file, WORKSPACE, SUBJECT, "a.txt").key()).endsWith("/a.txt");
    assertThat(service.upload(file, WORKSPACE, SUBJECT, "root\\sub\\a.txt").key()).endsWith("/sub/a.txt");
  }

  @Test
  void deletesThroughTheQuotaService() {
    service.delete("uploads/key", WORKSPACE, SUBJECT);

    verify(storageQuota).delete(SUBJECT, WORKSPACE, "uploads/key");
  }
}
