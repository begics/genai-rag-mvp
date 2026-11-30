package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;

import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.UploadedObjectStore;
import org.springframework.http.HttpStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;

@Tag("negative")
class DocumentUploadServiceTest {
  private final S3ObjectWriter objectWriter = org.mockito.Mockito.mock(S3ObjectWriter.class);
  private final UploadedObjectStore uploadedObjects = org.mockito.Mockito.mock(UploadedObjectStore.class);
  private final StorageQuotaService storageQuota = org.mockito.Mockito.mock(StorageQuotaService.class);
  private final SpeechTranscription transcription = org.mockito.Mockito.mock(SpeechTranscription.class);
  private final DocumentParser documentParser = org.mockito.Mockito.mock(DocumentParser.class);
  private final DocumentUploadService service =
      new DocumentUploadService(objectWriter, uploadedObjects, storageQuota, transcription, documentParser);

  @BeforeEach
  void configureDoclingForUploadTests() {
    org.mockito.Mockito.when(documentParser.available()).thenReturn(true);
  }

  @Test
  void uploadsTextAndPdfAsIndexableFiles() {
    for (String filename : new String[] {"notes.txt", "manual.PDF", "data.csv"}) {
      MockMultipartFile file = new MockMultipartFile("file", filename, "application/octet-stream",
          (filename.endsWith(".PDF") ? "%PDF-1.7 content" : "content").getBytes(StandardCharsets.UTF_8));

      var uploaded = service.upload(file);

      assertThat(uploaded.filename()).isEqualTo(filename);
      assertThat(uploaded.indexable()).isTrue();
      assertThat(uploaded.key()).startsWith("uploads/");
      verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
      verify(uploadedObjects).record(
          uploaded.key(), WorkspaceAccessService.LEGACY_WORKSPACE_ID, "legacy-test-subject");
    }
    verify(storageQuota, times(3)).checkS3Upload(eq("legacy-test-subject"),
        eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), anyLong());
  }

  @Test
  void uploadsPngAndJpegPhotosAsIndexableFiles() {
    var png = new MockMultipartFile("file", "scan.png", "application/octet-stream",
        new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a});
    var jpeg = new MockMultipartFile("file", "photo.jpeg", "application/octet-stream",
        new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff});

    var uploadedPng = service.upload(png);
    var uploadedJpeg = service.upload(jpeg);

    assertThat(uploadedPng.contentType()).isEqualTo("image/png");
    assertThat(uploadedPng.indexable()).isTrue();
    assertThat(uploadedJpeg.contentType()).isEqualTo("image/jpeg");
    assertThat(uploadedJpeg.indexable()).isTrue();
    verify(objectWriter).write(uploadedPng.key(), "image/png", png);
    verify(objectWriter).write(uploadedJpeg.key(), "image/jpeg", jpeg);
  }

  @Test
  void uploadsOfficeDocumentsWhenDoclingIsConfigured() {
    org.mockito.Mockito.when(documentParser.available()).thenReturn(true);
    for (String filename : new String[] {"brief.docx", "slides.pptx", "budget.xlsx"}) {
      MockMultipartFile file = new MockMultipartFile(
          "file", filename, "application/octet-stream", new byte[] {'P', 'K', 3, 4, 0});

      var uploaded = service.upload(file);

      assertThat(uploaded.indexable()).isTrue();
      assertThat(uploaded.contentType()).startsWith("application/vnd.openxmlformats-officedocument.");
      verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
    }
  }

  @Test
  void rejectsOfficeDocumentsBeforeStorageWhenDoclingIsDisabled() {
    org.mockito.Mockito.when(documentParser.available()).thenReturn(false);
    MockMultipartFile file = new MockMultipartFile(
        "file", "brief.docx", "application/octet-stream", new byte[] {'P', 'K', 3, 4, 0});

    assertThatThrownBy(() -> service.upload(file))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("requires the local Docling service")
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    verifyNoInteractions(objectWriter);
  }

  @Test
  void acceptsFilesAtTheTwentyMebibyteUploadLimit() {
    byte[] content = new byte[20 * 1024 * 1024];
    java.util.Arrays.fill(content, (byte) 'a');
    MockMultipartFile file = new MockMultipartFile("file", "large.txt", "text/plain", content);

    var uploaded = service.upload(file);

    assertThat(uploaded.sizeBytes()).isEqualTo(20L * 1024 * 1024);
    verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
  }

  @Test
  void rejectsFilesOverTheTwentyMebibyteLimitForEveryFileType() {
    byte[] content = new byte[20 * 1024 * 1024 + 1];
    java.util.Arrays.fill(content, (byte) 'a');
    MockMultipartFile textFile = new MockMultipartFile("file", "large.txt", "text/plain", content);
    content[0] = 'I';
    content[1] = 'D';
    content[2] = '3';
    MockMultipartFile audioFile = new MockMultipartFile("file", "large.mp3", "audio/mpeg", content);

    for (MockMultipartFile file : new MockMultipartFile[] {textFile, audioFile}) {
      assertThatThrownBy(() -> service.upload(file))
          .isInstanceOf(ResponseStatusException.class)
          .hasMessageContaining("Files must be 20 MiB or smaller")
          .extracting(error -> ((ResponseStatusException) error).getStatusCode())
          .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
    }
    verifyNoInteractions(objectWriter);
  }

  @Test
  void uploadsAudioAndVideoButMarksThemNotIndexable() {
    for (String filename : new String[] {"talk.mp3", "demo.mp4"}) {
      MockMultipartFile file = new MockMultipartFile("file", filename, "application/octet-stream",
          filename.endsWith(".mp3")
              ? "ID3".getBytes(StandardCharsets.US_ASCII)
              : new byte[] {0, 0, 0, 0, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'});

      var uploaded = service.upload(file);

      assertThat(uploaded.indexable()).isFalse();
      verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
    }
  }

  @Test
  void marksSupportedAudioAsIndexableWhenTranscriptionIsConfigured() {
    org.mockito.Mockito.when(transcription.available()).thenReturn(true);
    MockMultipartFile file = new MockMultipartFile(
        "file", "talk.mp3", "application/octet-stream", "ID3".getBytes(StandardCharsets.US_ASCII));

    var uploaded = service.upload(file);

    assertThat(uploaded.indexable()).isTrue();
    verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
  }

  @Test
  void rejectsUnsupportedFilesWithoutWritingToStorage() {
    MockMultipartFile file = new MockMultipartFile("file", "program.exe", "application/octet-stream",
        new byte[] {1});

    assertThatThrownBy(() -> service.upload(file))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Supported file types");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void rejectsVideoFormatsWithoutAConfiguredTranscriptionFlow() {
    MockMultipartFile file = new MockMultipartFile("file", "clip.mov", "video/quicktime",
        new byte[] {0, 0, 0, 0, 'f', 't', 'y', 'p', 'q', 't', ' ', ' '});

    assertThatThrownBy(() -> service.upload(file))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Supported file types");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void sanitizesUploadedFilenameAndKeepsItWithinAnOpaqueUniqueKey() {
    MockMultipartFile file = new MockMultipartFile("file", "../../private notes.pdf", "application/pdf",
        "%PDF-1.7 content".getBytes(StandardCharsets.UTF_8));

    var uploaded = service.upload(file);

    assertThat(uploaded.filename()).isEqualTo("private notes.pdf");
    assertThat(uploaded.key()).endsWith("/private notes.pdf");
  }

  @Test
  void preservesSafeDirectoryRelativePathsWithoutTheSelectedRootDirectory() {
    var file = new MockMultipartFile("file", "invoice.pdf", "application/pdf",
        "%PDF-1.7 content".getBytes(StandardCharsets.UTF_8));
    var uploaded = service.upload(file, java.util.UUID.randomUUID(), "owner", "Accounts/2026/May/invoice.pdf");

    assertThat(uploaded.key()).endsWith("/2026/May/invoice.pdf");
    verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
  }

  @Test
  void rejectsTraversalInDirectoryRelativePaths() {
    var file = new MockMultipartFile("file", "invoice.pdf", "application/pdf",
        "%PDF-1.7 content".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> service.upload(file, java.util.UUID.randomUUID(), "owner", "root/../invoice.pdf"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Invalid directory-relative file path");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void rejectsFilesWhoseContentDoesNotMatchTheirExtension() {
    MockMultipartFile executable = new MockMultipartFile(
        "file", "notes.pdf", "application/pdf", "not a pdf".getBytes(StandardCharsets.UTF_8));
    MockMultipartFile invalidUtf8 = new MockMultipartFile(
        "file", "notes.txt", "text/plain", new byte[] {(byte) 0xc3, (byte) 0x28});
    MockMultipartFile invalidImage = new MockMultipartFile(
        "file", "photo.jpg", "image/jpeg", "not a JPEG".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> service.upload(executable))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("does not match");
    assertThatThrownBy(() -> service.upload(invalidUtf8))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("does not match");
    assertThatThrownBy(() -> service.upload(invalidImage))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("does not match");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void rejectsGeneratedInvalidBinaryFixturesBeforeWritingToStorage() throws IOException {
    for (String filename : new String[] {"invalid-pdf.pdf", "invalid-png.png", "invalid-jpeg.jpg"}) {
      byte[] content = Files.readAllBytes(
          Path.of("..", "..", "tests", "upload-validation", "invalid-files", filename));
      MockMultipartFile file =
          new MockMultipartFile("file", filename, "application/octet-stream", content);

      assertThatThrownBy(() -> service.upload(file))
          .as("invalid fixture %s", filename)
          .isInstanceOf(ResponseStatusException.class)
          .hasMessageContaining("does not match");
    }
    verifyNoInteractions(objectWriter);
  }

  @Test
  void deletesTheWrittenObjectWhenDatabaseRegistrationFails() {
    MockMultipartFile file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));
    org.mockito.Mockito.doThrow(new IllegalStateException("database unavailable"))
        .when(uploadedObjects).record(
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString());

    assertThatThrownBy(() -> service.upload(file))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("database unavailable");

    verify(objectWriter).write(
        org.mockito.ArgumentMatchers.anyString(), eq("text/plain"), eq(file));
    verify(objectWriter).delete(org.mockito.ArgumentMatchers.anyString());
  }

  @Test
  void replaysMatchingIdempotentUploadWithoutWritingASecondObject() {
    var file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "stable content".getBytes(StandardCharsets.UTF_8));
    var existing = new java.util.concurrent.atomic.AtomicReference<UploadedObjectStore.IdempotentUpload>();
    org.mockito.Mockito.when(uploadedObjects.findIdempotent(
        eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), eq("owner"), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> java.util.Optional.ofNullable(existing.get()));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID),
        eq("owner"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> {
          if (existing.get() != null) return false;
          existing.set(new UploadedObjectStore.IdempotentUpload(
              invocation.getArgument(0), invocation.getArgument(4)));
          return true;
        });

    var first = service.upload(file, WorkspaceAccessService.LEGACY_WORKSPACE_ID, "owner", null, "retry-token");
    var replay = service.upload(file, WorkspaceAccessService.LEGACY_WORKSPACE_ID, "owner", null, "retry-token");

    assertThat(replay.key()).isEqualTo(first.key());
    verify(objectWriter, times(1)).write(first.key(), "text/plain", file);
    verify(storageQuota, times(1)).checkS3Upload(eq("owner"),
        eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), anyLong());
  }

  @Test
  void rejectsReusingAnUploadIdempotencyKeyForDifferentContent() {
    var firstFile = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "first".getBytes(StandardCharsets.UTF_8));
    var secondFile = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "second".getBytes(StandardCharsets.UTF_8));
    var existing = new java.util.concurrent.atomic.AtomicReference<UploadedObjectStore.IdempotentUpload>();
    org.mockito.Mockito.when(uploadedObjects.findIdempotent(
        eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), eq("owner"), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> java.util.Optional.ofNullable(existing.get()));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID),
        eq("owner"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> {
          existing.set(new UploadedObjectStore.IdempotentUpload(
              invocation.getArgument(0), invocation.getArgument(4)));
          return true;
        });
    service.upload(firstFile, WorkspaceAccessService.LEGACY_WORKSPACE_ID, "owner", null, "retry-token");

    assertThatThrownBy(() -> service.upload(
        secondFile, WorkspaceAccessService.LEGACY_WORKSPACE_ID, "owner", null, "retry-token"))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    verify(objectWriter, times(1)).write(
        org.mockito.ArgumentMatchers.anyString(), eq("text/plain"), eq(firstFile));
  }

  @Test
  void deletesTheObjectIfTheTransactionRollsBackAfterRegistration() {
    MockMultipartFile file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));
    org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
    try {
      var uploaded = service.upload(file);
      var synchronizations =
          org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();

      assertThat(synchronizations).hasSize(1);
      synchronizations.getFirst().afterCompletion(
          org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK);

      verify(objectWriter).delete(uploaded.key());
    } finally {
      org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
    }
  }
}
