package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.storage.FileMalwareScanner;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DocumentIngestionPipelineTest {
  private static final UUID WORKSPACE_ID = UUID.fromString("54af2349-97ae-4a56-a97b-737c09a38ae8");
  private static final String TRANSCRIPT = "Synthetic voice says the test phrase.";

  @Test
  void screensPdfImageAndOfficeDocumentsWithDoclingAfterMalwareScanAndBeforeApproval() {
    for (String filename : List.of("manual.pdf", "receipt.png", "brief.docx", "budget.xlsx", "slides.pptx")) {
      byte[] content = filename.endsWith(".pdf")
          ? "%PDF-1.7 synthetic".getBytes(StandardCharsets.US_ASCII)
          : filename.endsWith(".png")
              ? png()
              : new byte[] {'P', 'K', 3, 4, 0};
      String extracted = "Extracted text from " + filename;
      assertPipeline(filename, content, extracted, extracted::equals, true, false);
    }
  }

  @Test
  void screensUtf8TextWithoutCallingDocling() {
    String extracted = "Synthetic text has enough readable content for extraction.";
    assertPipeline(
        "notes.txt", extracted.getBytes(StandardCharsets.UTF_8), extracted, extracted::equals, false, false);
  }

  @Test
  void transcribesAudioThroughAControlledTranscriberBeforeScreeningAndIndexing() {
    assertPipeline(
        "interview.mp3",
        "synthetic audio fixture".getBytes(StandardCharsets.US_ASCII),
        TRANSCRIPT,
        TRANSCRIPT::equals,
        false,
        true);
  }

  private static void assertPipeline(
      String filename,
      byte[] content,
      String extractedValue,
      Predicate<String> extractedTextAssertion,
      boolean useDocling,
      boolean isAudio) {
    S3Client s3 = mock(S3Client.class);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(content));
    FileMalwareScanner scanner = mock(FileMalwareScanner.class);
    SpeechTranscription transcription = mock(SpeechTranscription.class);
    DocumentParser documentParser = mock(DocumentParser.class);
    org.mockito.Mockito.doCallRealMethod().when(documentParser).extractWithLayout(any(), any(), any());
    List<String> pipelineEvents = new ArrayList<>();
    List<Stage> stages = new ArrayList<>();
    doAnswer(invocation -> {
      pipelineEvents.add("scan");
      return null;
    }).when(scanner).scan(content);
    if (useDocling) {
      when(documentParser.available()).thenReturn(true);
      when(documentParser.extract(eq(filename), any(String.class), eq(content))).thenAnswer(invocation -> {
        pipelineEvents.add("docling");
        return extractedValue;
      });
    }
    if (isAudio) {
      when(transcription.available()).thenReturn(true);
      when(transcription.transcribe(filename, content)).thenAnswer(invocation -> {
        pipelineEvents.add("transcribe");
        return TRANSCRIPT;
      });
    }
    S3DocumentReader reader = new S3DocumentReader(
        s3, "rag-documents", transcription, scanner, documentParser, null, TraceOperations.noop());

    IndexingJobStore jobs = mock(IndexingJobStore.class);
    IndexingTarget indexingTarget = mock(IndexingTarget.class);
    DocumentRiskScreening screening = mock(DocumentRiskScreening.class);
    IndexingJobWorker worker = new IndexingJobWorker(
        jobs, indexingTarget, reader, screening, new ObjectMapper());
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WORKSPACE_ID + "/" + filename;
    IndexingJob queued = new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX", WORKSPACE_ID);
    AtomicReference<String> screenedText = new AtomicReference<>();

    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(queued));
    doAnswer(invocation -> {
      stages.add(invocation.getArgument(1));
      return null;
    }).when(jobs).updateStage(eq(claim(id)), any(Stage.class));
    when(screening.evaluate(any())).thenAnswer(invocation -> {
      String text = invocation.getArgument(0);
      pipelineEvents.add("screen");
      assertThat(extractedTextAssertion.test(text)).as("extracted text for %s", filename).isTrue();
      screenedText.set(text);
      return new DocumentRiskScreening.ScreeningResult(List.of());
    });

    worker.process(id);

    String text = screenedText.get();
    assertThat(text).isEqualTo(extractedValue);
    verify(jobs).saveScreeningText(claim(id), text);
    verify(jobs).awaitApproval(claim(id), text, "[]");
    verify(indexingTarget, never()).indexDocument(any());
    verify(screening).evaluate(text);
    verify(scanner).scan(content);
    if (useDocling) {
      assertThat(stages).containsSubsequence(Stage.READING, Stage.SCREENING);
      assertThat(pipelineEvents).containsSubsequence("scan", "docling", "screen");
      verify(documentParser).extract(eq(filename), any(String.class), eq(content));
    } else {
      org.mockito.Mockito.verifyNoInteractions(documentParser);
      if (isAudio) {
        assertThat(pipelineEvents).containsSubsequence("scan", "transcribe", "screen");
        verify(transcription).transcribe(filename, content);
      } else {
        assertThat(pipelineEvents).containsSubsequence("scan", "screen");
      }
    }

    IndexingJob approved = new IndexingJob(
        id, key, null, text, "PROCESSING", Stage.READING, 0, null, "INDEX", WORKSPACE_ID,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null);
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(indexingTarget.indexDocument(eq(
        new IndexingTarget.IndexDocumentRequest(key, WORKSPACE_ID, id))))
        .thenReturn(new IndexingTarget.IndexingResult("synthetic-document-id", 1));

    worker.process(id);

    verify(indexingTarget).indexDocument(
        new IndexingTarget.IndexDocumentRequest(key, WORKSPACE_ID, id));
    verify(jobs).complete(claim(id), "synthetic-document-id", 1);
  }

  private static byte[] png() {
    try (var output = new java.io.ByteArrayOutputStream()) {
      javax.imageio.ImageIO.write(
          new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", output);
      return output.toByteArray();
    } catch (java.io.IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(
        GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(bytes)));
  }

  private static IndexingJobStore.Claim claim(UUID id) {
    return new IndexingJobStore.Claim(id, 1);
  }
}
