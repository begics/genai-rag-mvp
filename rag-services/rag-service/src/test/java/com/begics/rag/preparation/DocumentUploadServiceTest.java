package com.begics.rag.preparation;


import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.UploadedObjectStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@Tag("negative")
class DocumentUploadServiceTest {
  private static final java.util.UUID WORKSPACE = java.util.UUID.fromString("9b8a7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
  private static final String SUBJECT = "uploader";
  private final S3ObjectWriter objectWriter = org.mockito.Mockito.mock(S3ObjectWriter.class);
  private final UploadedObjectStore uploadedObjects = org.mockito.Mockito.mock(UploadedObjectStore.class);
  private final StorageQuotaService storageQuota = org.mockito.Mockito.mock(StorageQuotaService.class);
  private final SpeechTranscription transcription = org.mockito.Mockito.mock(SpeechTranscription.class);
  private final DocumentUploadService service =
      new DocumentUploadService(objectWriter, uploadedObjects, storageQuota, transcription,
          org.springframework.transaction.support.TransactionOperations.withoutTransaction());

  @Test
  void uploadsTextAndPdfAsIndexableFiles() throws Exception {
    for (String filename : new String[] {"notes.txt", "manual.PDF", "data.csv"}) {
      MockMultipartFile file = new MockMultipartFile("file", filename, "application/octet-stream",
          (filename.endsWith(".PDF") ? "%PDF-1.7 content" : "content").getBytes(StandardCharsets.UTF_8));

      var uploaded = service.upload(file, WORKSPACE, SUBJECT);

      assertThat(uploaded.filename()).isEqualTo(filename);
      assertThat(uploaded.indexable()).isTrue();
      assertThat(uploaded.key()).startsWith("uploads/");
      verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
      verify(uploadedObjects).record(
          uploaded.key(), WORKSPACE, SUBJECT, sha256(file.getBytes()));
    }
    verify(storageQuota, times(3)).checkS3Upload(eq(SUBJECT),
        eq(WORKSPACE), anyLong());
  }

  @Test
  void checksTheQuotaOnceForTheWholeBatchWithTheAggregateOfNewFiles() {
    MockMultipartFile first = new MockMultipartFile("files", "a.txt", "text/plain", "12345".getBytes(StandardCharsets.UTF_8));
    MockMultipartFile second = new MockMultipartFile("files", "b.txt", "text/plain", "1234567".getBytes(StandardCharsets.UTF_8));
    MockMultipartFile third = new MockMultipartFile("files", "c.txt", "text/plain", "123".getBytes(StandardCharsets.UTF_8));

    service.uploadBatch(List.of(first, second, third), null, WORKSPACE, SUBJECT, null);

    verify(storageQuota, times(1)).checkS3Upload(SUBJECT, WORKSPACE, 15L);
  }

  @Test
  void uploadsPngAndJpegPhotosAsIndexableFiles() {
    var png = new MockMultipartFile("file", "scan.png", "application/octet-stream",
        new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a});
    var jpeg = new MockMultipartFile("file", "photo.jpeg", "application/octet-stream",
        new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff});

    var uploadedPng = service.upload(png, WORKSPACE, SUBJECT);
    var uploadedJpeg = service.upload(jpeg, WORKSPACE, SUBJECT);

    assertThat(uploadedPng.contentType()).isEqualTo("image/png");
    assertThat(uploadedPng.indexable()).isTrue();
    assertThat(uploadedJpeg.contentType()).isEqualTo("image/jpeg");
    assertThat(uploadedJpeg.indexable()).isTrue();
    verify(objectWriter).write(uploadedPng.key(), "image/png", png);
    verify(objectWriter).write(uploadedJpeg.key(), "image/jpeg", jpeg);
  }

  @Test
  void acceptsOfficeDocumentsForTheRequiredExtractorPipeline() {
    for (String filename : new String[] {"brief.docx", "slides.pptx", "budget.xlsx"}) {
      MockMultipartFile file = new MockMultipartFile(
          "file", filename, "application/octet-stream", new byte[] {'P', 'K', 3, 4, 0});

      var uploaded = service.upload(file, WORKSPACE, SUBJECT);

      assertThat(uploaded.indexable()).isTrue();
      assertThat(uploaded.contentType()).startsWith("application/vnd.openxmlformats-officedocument.");
      verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
    }
  }


  @Test
  void acceptsEpubRtfHtmlAndJsonAsIndexableDocuments() {
    byte[] epub = new byte[64];
    System.arraycopy(new byte[] {'P', 'K', 3, 4}, 0, epub, 0, 4);
    System.arraycopy("mimetypeapplication/epub+zip".getBytes(StandardCharsets.US_ASCII), 0, epub, 30, 28);
    Map<String, byte[]> files = Map.of(
        "novel.epub", epub,
        "hours.rtf", "{\\rtf1\\ansi Opening hours}".getBytes(StandardCharsets.US_ASCII),
        "page.html", "<html><body>Zürich</body></html>".getBytes(StandardCharsets.UTF_8),
        "page.htm", "<p>hours</p>".getBytes(StandardCharsets.UTF_8),
        "facts.json", "{\"clinic\": \"Lac\", \"hours\": [8, 18]}".getBytes(StandardCharsets.UTF_8));
    Map<String, String> types = Map.of("novel.epub", "application/epub+zip", "hours.rtf", "application/rtf",
        "page.html", "text/html", "page.htm", "text/html", "facts.json", "application/json");
    files.forEach((filename, content) -> {
      MockMultipartFile file = new MockMultipartFile("file", filename, "application/octet-stream", content);

      var uploaded = service.upload(file, WORKSPACE, SUBJECT);

      assertThat(uploaded.indexable()).as(filename).isTrue();
      assertThat(uploaded.contentType()).as(filename).isEqualTo(types.get(filename));
    });
  }

  @Test
  void rejectsBooksAndDataWhoseContentDoesNotMatchTheirExtension() {
    Map<String, byte[]> files = Map.of(
        "office.epub", new byte[] {'P', 'K', 3, 4, 0},
        "words.rtf", "just words".getBytes(StandardCharsets.US_ASCII),
        "broken.json", "{\"clinic\": ".getBytes(StandardCharsets.UTF_8),
        "two.json", "{} {}".getBytes(StandardCharsets.UTF_8),
        "latin1.html", new byte[] {'<', 'p', '>', (byte) 0xfc, '<', '/', 'p', '>'});
    files.forEach((filename, content) -> assertThatThrownBy(() -> service.upload(
        new MockMultipartFile("file", filename, "application/octet-stream", content), WORKSPACE, SUBJECT))
        .as(filename).isInstanceOf(ResponseStatusException.class).hasMessageContaining("does not match"));
    verifyNoInteractions(objectWriter);
  }

  @Test
  void acceptsFilesAtTheFiftyMebibyteUploadLimit() throws IOException {
    MultipartFile file = textFile("large.txt", 50L * 1024 * 1024);

    var uploaded = service.upload(file, WORKSPACE, SUBJECT);

    assertThat(uploaded.sizeBytes()).isEqualTo(50L * 1024 * 1024);
    verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
  }

  @Test
  void rejectsFilesOverTheFiftyMebibyteLimitForEveryFileType() {
    MultipartFile textFile = textFile("large.txt", 50L * 1024 * 1024 + 1);
    MultipartFile audioFile = textFile("large.mp3", 50L * 1024 * 1024 + 1);

    for (MultipartFile file : new MultipartFile[] {textFile, audioFile}) {
      assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT))
          .isInstanceOf(ResponseStatusException.class)
          .hasMessageContaining("52428800 byte limit")
          .extracting(error -> ((ResponseStatusException) error).getStatusCode())
          .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
    }
    verifyNoInteractions(objectWriter);
  }

  @Test
  void enforcesBatchCountAndAggregateSizeBeforeWritingAnyObject() {
    var file = new MockMultipartFile("files", "one.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> service.uploadBatch(
        java.util.Collections.nCopies(51, file), null,
        WORKSPACE, "subject", null))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("at most 50 files");

    List<MultipartFile> overLimit = java.util.stream.IntStream.range(0, 6)
        .mapToObj(index -> textFile("large-" + index + ".txt",
            index == 5 ? 1 : 50L * 1024 * 1024))
        .toList();
    assertThatThrownBy(() -> service.uploadBatch(
        overLimit, null, WORKSPACE, "subject", null))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("exceeds 262144000 bytes");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void acceptsAnAggregateBatchAtTheTwoHundredFiftyMebibyteLimit() {
    List<MultipartFile> files = java.util.stream.IntStream.range(0, 5)
        .mapToObj(index -> textFile("large-" + index + ".txt", 50L * 1024 * 1024))
        .toList();

    var uploaded = service.uploadBatch(
        files, null, WORKSPACE, "subject", null);

    assertThat(uploaded).hasSize(5);
    assertThat(uploaded.stream().map(item -> item.sizeBytes()).toList())
        .containsOnly(50L * 1024 * 1024);
  }

  @Test
  void acceptsBatchAtTheFiftyFileLimit() {
    List<MultipartFile> files = java.util.stream.IntStream.range(0, 50)
        .mapToObj(index -> textFile("file-" + index + ".txt", 1))
        .toList();

    assertThat(service.uploadBatch(files, null, WORKSPACE, SUBJECT, null)).hasSize(50);
  }

  @Test
  void enforcesConfiguredFileCountAndBatchLimitsBeforeStorage() {
    var configured = new DocumentUploadService(objectWriter, uploadedObjects, storageQuota, transcription,
        org.springframework.transaction.support.TransactionOperations.withoutTransaction(),
        new DocumentLimits(4, 2, 6, 100, 100, 20));
    var small = textFile("small.txt", 3);
    var large = textFile("large.txt", 5);
    assertThatThrownBy(() -> configured.upload(large, WORKSPACE, SUBJECT))
        .hasMessageContaining("4 byte limit").hasMessageContaining("retry");
    assertThatThrownBy(() -> configured.uploadBatch(List.of(small, small, small), null, WORKSPACE, SUBJECT, null))
        .hasMessageContaining("at most 2 files");
    assertThatThrownBy(() -> configured.uploadBatch(List.of(small, textFile("other.txt", 4)),
        null, WORKSPACE, SUBJECT, null)).hasMessageContaining("exceeds 6 bytes");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void uploadsBatchFilesAndPreservesRelativePaths() {
    var first = new MockMultipartFile("files", "one.txt", "text/plain", "one".getBytes(StandardCharsets.UTF_8));
    var second = new MockMultipartFile("files", "two.txt", "text/plain", "two".getBytes(StandardCharsets.UTF_8));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WORKSPACE),
        eq("subject"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(true);

    var uploaded = service.uploadBatch(
        List.of(first, second), List.of("", "root/folder/two.txt"),
        WORKSPACE, "subject", "batch-token");

    assertThat(uploaded).hasSize(2);
    assertThat(uploaded.get(1).key()).endsWith("/folder/two.txt");
    verify(objectWriter).write(uploaded.get(0).key(), "text/plain", first);
    verify(objectWriter).write(uploaded.get(1).key(), "text/plain", second);
  }

  @Test
  void uploadsAudioAndVideoButMarksThemNotIndexable() {
    for (String filename : new String[] {"talk.mp3", "demo.mp4"}) {
      MockMultipartFile file = new MockMultipartFile("file", filename, "application/octet-stream",
          filename.endsWith(".mp3")
              ? "ID3".getBytes(StandardCharsets.US_ASCII)
              : new byte[] {0, 0, 0, 0, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'});

      var uploaded = service.upload(file, WORKSPACE, SUBJECT);

      assertThat(uploaded.indexable()).isFalse();
      verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
    }
  }

  @Test
  void marksSupportedAudioAsIndexableWhenTranscriptionIsConfigured() {
    org.mockito.Mockito.when(transcription.available()).thenReturn(true);
    MockMultipartFile file = new MockMultipartFile(
        "file", "talk.mp3", "application/octet-stream", "ID3".getBytes(StandardCharsets.US_ASCII));

    var uploaded = service.upload(file, WORKSPACE, SUBJECT);

    assertThat(uploaded.indexable()).isTrue();
    verify(objectWriter).write(uploaded.key(), uploaded.contentType(), file);
  }

  @Test
  void rejectsUnsupportedFilesWithoutWritingToStorage() {
    MockMultipartFile file = new MockMultipartFile("file", "program.exe", "application/octet-stream",
        new byte[] {1});

    assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Supported file types");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void rejectsVideoFormatsWithoutAConfiguredTranscriptionFlow() {
    MockMultipartFile file = new MockMultipartFile("file", "clip.mov", "video/quicktime",
        new byte[] {0, 0, 0, 0, 'f', 't', 'y', 'p', 'q', 't', ' ', ' '});

    assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Supported file types");
    verifyNoInteractions(objectWriter);
  }

  @Test
  void sanitizesUploadedFilenameAndKeepsItWithinAnOpaqueUniqueKey() {
    MockMultipartFile file = new MockMultipartFile("file", "../../private notes.pdf", "application/pdf",
        "%PDF-1.7 content".getBytes(StandardCharsets.UTF_8));

    var uploaded = service.upload(file, WORKSPACE, SUBJECT);

    assertThat(uploaded.filename()).isEqualTo("private notes.pdf");
    assertThat(uploaded.key()).endsWith("/private notes.pdf");
  }

  @Test
  void spellsOutNonAsciiLettersInFileNamesInsteadOfReplacingThem() {
    // "Prüfung.pdf" was stored as "Pr_fung.pdf": names keep ASCII only, now spelt out where a reader expects it.
    for (String[] pair : new String[][] {
        {"Prüfung Größe.pdf", "Pruefung Groesse.pdf"}, {"Résumé.pdf", "Resume.pdf"}, {"报告.pdf", "__.pdf"}}) {
      var file = new MockMultipartFile("file", pair[0], "application/pdf",
          "%PDF-1.7 content".getBytes(StandardCharsets.UTF_8));
      var uploaded = service.upload(file, WORKSPACE, SUBJECT);
      assertThat(uploaded.filename()).isEqualTo(pair[1]);
      assertThat(uploaded.key()).endsWith("/" + pair[1]);
    }
    // A folder upload spells out its directories the same way, so the path still ends with the file's own name.
    var inFolder = new MockMultipartFile("file", "Prüfung.pdf", "application/pdf",
        "%PDF-1.7 content".getBytes(StandardCharsets.UTF_8));
    var uploaded = service.upload(inFolder, java.util.UUID.randomUUID(), "owner", "Berichte/Zürich/Prüfung.pdf");
    assertThat(uploaded.key()).endsWith("/Zuerich/Pruefung.pdf");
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

    assertThatThrownBy(() -> service.upload(executable, WORKSPACE, SUBJECT))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("does not match");
    assertThatThrownBy(() -> service.upload(invalidUtf8, WORKSPACE, SUBJECT))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("does not match");
    assertThatThrownBy(() -> service.upload(invalidImage, WORKSPACE, SUBJECT))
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

      assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT))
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
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

    assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("database unavailable");

    verify(objectWriter).write(
        org.mockito.ArgumentMatchers.anyString(), eq("text/plain"), eq(file));
    verify(objectWriter).delete(org.mockito.ArgumentMatchers.anyString());
  }

  @Test
  void registersNothingWhenObjectStorageIsUnavailable() {
    MockMultipartFile file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));
    var outage = software.amazon.awssdk.core.exception.SdkClientException.create("S3 unreachable");
    org.mockito.Mockito.doThrow(outage).when(objectWriter).write(
        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.any());

    assertThatThrownBy(() -> service.upload(file, WORKSPACE, SUBJECT)).isSameAs(outage);

    verify(uploadedObjects, org.mockito.Mockito.never()).record(
        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
        org.mockito.ArgumentMatchers.anyString());
  }

  @Test
  void replaysMatchingIdempotentUploadWithoutWritingASecondObject() {
    var file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "stable content".getBytes(StandardCharsets.UTF_8));
    var existing = new java.util.concurrent.atomic.AtomicReference<UploadedObjectStore.IdempotentUpload>();
    org.mockito.Mockito.when(uploadedObjects.findIdempotent(
        eq(WORKSPACE), eq("owner"), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> java.util.Optional.ofNullable(existing.get()));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WORKSPACE),
        eq("owner"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> {
          if (existing.get() != null) return false;
          existing.set(new UploadedObjectStore.IdempotentUpload(
              invocation.getArgument(0), invocation.getArgument(4)));
          return true;
        });

    var first = service.upload(file, WORKSPACE, "owner", null, "retry-token");
    var replay = service.upload(file, WORKSPACE, "owner", null, "retry-token");

    assertThat(replay.key()).isEqualTo(first.key());
    verify(objectWriter, times(1)).write(first.key(), "text/plain", file);
    verify(storageQuota, times(1)).checkS3Upload(eq("owner"),
        eq(WORKSPACE), anyLong());
  }

  @Test
  void rejectsReusingAnUploadIdempotencyKeyForDifferentContent() {
    var firstFile = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "first".getBytes(StandardCharsets.UTF_8));
    var secondFile = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "second".getBytes(StandardCharsets.UTF_8));
    var existing = new java.util.concurrent.atomic.AtomicReference<UploadedObjectStore.IdempotentUpload>();
    org.mockito.Mockito.when(uploadedObjects.findIdempotent(
        eq(WORKSPACE), eq("owner"), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> java.util.Optional.ofNullable(existing.get()));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WORKSPACE),
        eq("owner"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> {
          existing.set(new UploadedObjectStore.IdempotentUpload(
              invocation.getArgument(0), invocation.getArgument(4)));
          return true;
        });
    service.upload(firstFile, WORKSPACE, "owner", null, "retry-token");

    assertThatThrownBy(() -> service.upload(
        secondFile, WORKSPACE, "owner", null, "retry-token"))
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
      var uploaded = service.upload(file, WORKSPACE, SUBJECT);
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

  @Test
  void rejectsEmptyFilesAndMalformedIdempotencyKeysBeforeStorage() {
    var empty = new MockMultipartFile("file", "notes.txt", "text/plain", new byte[0]);
    var file = new MockMultipartFile("file", "notes.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> service.upload(empty, WORKSPACE, SUBJECT))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    assertThatThrownBy(() -> service.upload(
        file, WORKSPACE, "owner", null, "contains a space"))
        .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
          assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(error.getReason()).contains("Idempotency-Key");
        });
    verifyNoInteractions(objectWriter, uploadedObjects, storageQuota);
  }

  @Test
  void returnsTheRegisteredUploadWhenAConcurrentRequestWithTheSameContentWinsTheRace() {
    var file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "stable content".getBytes(StandardCharsets.UTF_8));
    var winner = new java.util.concurrent.atomic.AtomicReference<UploadedObjectStore.IdempotentUpload>();
    org.mockito.Mockito.when(uploadedObjects.findIdempotent(
        eq(WORKSPACE), eq("owner"), org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> java.util.Optional.ofNullable(winner.get()));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WORKSPACE),
        eq("owner"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(invocation -> {
          winner.set(new UploadedObjectStore.IdempotentUpload(
              invocation.getArgument(0), invocation.getArgument(4)));
          return false;
        });

    var uploaded = service.upload(file, WORKSPACE, "owner", null, "retry-token");

    assertThat(uploaded.key()).isEqualTo(winner.get().key());
    verify(objectWriter, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.anyString());
  }

  @Test
  void removesItsObjectWhenAConcurrentRequestRegisteredDifferentContentUnderTheSameKey() {
    var file = new MockMultipartFile(
        "file", "notes.txt", "text/plain", "my content".getBytes(StandardCharsets.UTF_8));
    org.mockito.Mockito.when(uploadedObjects.findIdempotent(
        eq(WORKSPACE), eq("owner"), org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(java.util.Optional.empty())
        .thenReturn(java.util.Optional.of(
            new UploadedObjectStore.IdempotentUpload("uploads/other/notes.txt", "f".repeat(64))));
    org.mockito.Mockito.when(uploadedObjects.record(
        org.mockito.ArgumentMatchers.anyString(), eq(WORKSPACE),
        eq("owner"), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(false);

    assertThatThrownBy(() -> service.upload(
        file, WORKSPACE, "owner", null, "retry-token"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    var writtenKey = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(objectWriter).write(writtenKey.capture(), eq("text/plain"), eq(file));
    verify(objectWriter, times(1)).delete(writtenKey.getValue());
  }

  @Test
  void rejectsMalformedBatchesBeforeWritingAnyObject() {
    var file = new MockMultipartFile("files", "a.txt", "text/plain", "a".getBytes(StandardCharsets.UTF_8));
    var empty = new MockMultipartFile("files", "b.txt", "text/plain", new byte[0]);
    var workspace = WORKSPACE;

    for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call
        : List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
            () -> service.uploadBatch(List.of(), null, workspace, "owner", null),
            () -> service.uploadBatch(null, null, workspace, "owner", null),
            () -> service.uploadBatch(List.of(file), List.of("a.txt", "extra.txt"), workspace, "owner", null),
            () -> service.uploadBatch(List.of(file), null, workspace, "owner", "bad key"),
            () -> service.uploadBatch(List.of(file, empty), null, workspace, "owner", null))) {
      assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
          error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
    verifyNoInteractions(objectWriter, uploadedObjects, storageQuota);
  }

  @Test
  void validatesEveryBatchFileBeforeOpeningATransactionOrWritingAnyObject() {
    var valid = new MockMultipartFile("files", "a.txt", "text/plain", "a".getBytes(StandardCharsets.UTF_8));
    var unsupported = new MockMultipartFile("files", "b.exe", "application/octet-stream", new byte[] {1});
    var transactions = org.mockito.Mockito.mock(org.springframework.transaction.support.TransactionOperations.class);
    var transactional = new DocumentUploadService(
        objectWriter, uploadedObjects, storageQuota, transcription, transactions);

    assertThatThrownBy(() -> transactional.uploadBatch(List.of(valid, unsupported), null, WORKSPACE, "owner", null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    verifyNoInteractions(transactions, objectWriter, uploadedObjects, storageQuota);
  }

  private static MultipartFile textFile(String filename, long size) {
    MultipartFile file = org.mockito.Mockito.mock(MultipartFile.class);
    org.mockito.Mockito.when(file.isEmpty()).thenReturn(false);
    org.mockito.Mockito.when(file.getSize()).thenReturn(size);
    org.mockito.Mockito.when(file.getOriginalFilename()).thenReturn(filename);
    try {
      org.mockito.Mockito.when(file.getInputStream()).thenAnswer(invocation -> new InputStream() {
        private long remaining = size;

        @Override
        public int read() {
          if (remaining == 0) return -1;
          remaining--;
          return 'a';
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
          if (remaining == 0) return -1;
          int count = (int) Math.min(remaining, length);
          java.util.Arrays.fill(buffer, offset, offset + count, (byte) 'a');
          remaining -= count;
          return count;
        }
      });
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
    return file;
  }

  @Test
  void theSameBytesAlreadyInTheWorkspaceAreNotStoredAgain() throws Exception {
    var copy = new MockMultipartFile("file", "copy of report.txt", "text/plain",
        "quarterly report".getBytes(StandardCharsets.UTF_8));
    String existing = "uploads/" + WORKSPACE + "/1111/report.txt";
    when(uploadedObjects.findByContent(WORKSPACE, sha256(copy.getBytes()))).thenReturn(java.util.Optional.of(existing));

    var uploaded = service.upload(copy, WORKSPACE, SUBJECT);

    assertThat(uploaded.key()).isEqualTo(existing);
    assertThat(uploaded.filename()).isEqualTo("copy of report.txt");
    assertThat(uploaded.duplicateOf()).isEqualTo("report.txt");
    verify(objectWriter, never()).write(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.any());
    verify(storageQuota, never()).checkS3Upload(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
        anyLong());
  }

  @Test
  void theSameFileTwiceInOneBatchIsStoredOnce() throws Exception {
    var first = new MockMultipartFile("files", "a.txt", "text/plain", "same".getBytes(StandardCharsets.UTF_8));
    var second = new MockMultipartFile("files", "b.txt", "text/plain", "same".getBytes(StandardCharsets.UTF_8));
    var other = new MockMultipartFile("files", "c.txt", "text/plain", "other".getBytes(StandardCharsets.UTF_8));

    var uploaded = service.uploadBatch(List.of(first, second, other), null, WORKSPACE, SUBJECT, null);

    assertThat(uploaded).hasSize(3);
    assertThat(uploaded.get(0).duplicateOf()).isNull();
    assertThat(uploaded.get(1).key()).isEqualTo(uploaded.get(0).key());
    assertThat(uploaded.get(1).filename()).isEqualTo("b.txt");
    assertThat(uploaded.get(1).duplicateOf()).isEqualTo("a.txt");
    assertThat(uploaded.get(2).duplicateOf()).isNull();
    verify(objectWriter, times(2)).write(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.any());
    verify(storageQuota).checkS3Upload(SUBJECT, WORKSPACE, 9L);
    verify(uploadedObjects).record(uploaded.get(0).key(), WORKSPACE, SUBJECT, sha256(first.getBytes()));
  }

  private static String sha256(byte[] bytes) throws Exception {
    return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
  }
}
