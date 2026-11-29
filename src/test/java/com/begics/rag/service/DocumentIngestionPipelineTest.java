package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels.IngestResponse;
import com.begics.rag.domain.DocumentOcr;
import com.begics.rag.domain.DocumentVision;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.storage.FileMalwareScanner;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import com.begics.rag.storage.TesseractDocumentOcr;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

class DocumentIngestionPipelineTest {
  private static final UUID WORKSPACE_ID = UUID.fromString("54af2349-97ae-4a56-a97b-737c09a38ae8");
  private static final String SCAN_TEXT = "OCR SAMPLE 4829";
  private static final String TRANSCRIPT = "Synthetic voice says the test phrase.";

  @Test
  void screensAndIndexesUtf8TextAndTextBasedPdfOnlyAfterOwnerApproval() throws Exception {
    byte[] textPdf = textPdf("Synthetic PDF has enough readable text for extraction.");
    assertPipeline(
        "notes.txt",
        "Synthetic text has enough readable content for extraction.".getBytes(StandardCharsets.UTF_8),
        value -> value.equals("Synthetic text has enough readable content for extraction."),
        false,
        false);
    assertPipeline(
        "manual.pdf",
        textPdf,
        value -> value.contains("Synthetic PDF has enough readable text for extraction."),
        false,
        false);
  }

  @Test
  void runsRealTesseractOnScannedPdfPagesAndUploadedImages() throws Exception {
    Assumptions.assumeTrue(tesseractSupportsEnglish(),
        "GitHub verify installs Tesseract with English data; local runs may omit this check.");
    byte[] scanImage = scannedImage();
    assertPipeline(
        "scanned.pdf",
        scannedPdf(scanImage),
        value -> normalized(value).contains(normalized(SCAN_TEXT)),
        true,
        false);
    assertPipeline(
        "receipt.png",
        scanImage,
        value -> normalized(value).contains(normalized(SCAN_TEXT)),
        true,
        false);
  }

  @Test
  void transcribesAudioThroughAControlledTranscriberBeforeScreeningAndIndexing() throws Exception {
    assertPipeline(
        "interview.mp3",
        "synthetic audio fixture".getBytes(StandardCharsets.US_ASCII),
        value -> value.equals(TRANSCRIPT),
        false,
        true);
  }

  private static void assertPipeline(
      String filename,
      byte[] content,
      Predicate<String> extractedTextAssertion,
      boolean useRealOcr,
      boolean isAudio) throws Exception {
    S3Client s3 = mock(S3Client.class);
    when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream(content));
    FileMalwareScanner scanner = mock(FileMalwareScanner.class);
    SpeechTranscription transcription = mock(SpeechTranscription.class);
    List<String> pipelineEvents = new ArrayList<>();
    doAnswer(invocation -> {
      pipelineEvents.add("scan");
      return null;
    }).when(scanner).scan(content);
    if (isAudio) {
      when(transcription.available()).thenReturn(true);
      when(transcription.transcribe(filename, content)).thenAnswer(invocation -> {
        pipelineEvents.add("transcribe");
        return TRANSCRIPT;
      });
    }
    DocumentOcr ocr = useRealOcr
        ? image -> {
          pipelineEvents.add("ocr");
          return new TesseractDocumentOcr("tesseract", "eng", 30_000).recognize(image);
        }
        : mock(DocumentOcr.class);
    ObjectProvider<DocumentVision> vision = mock(ObjectProvider.class);
    when(vision.getIfAvailable()).thenReturn(null);
    S3DocumentReader reader =
        new S3DocumentReader(s3, "rag-documents", transcription, scanner, ocr, vision, TraceOperations.noop());

    IndexingJobStore jobs = mock(IndexingJobStore.class);
    RagService ragService = mock(RagService.class);
    DocumentRiskScreening screening = mock(DocumentRiskScreening.class);
    IndexingJobWorker worker = new IndexingJobWorker(jobs, ragService, screening, new ObjectMapper());
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WORKSPACE_ID + "/" + filename;
    IndexingJob queued = new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX", WORKSPACE_ID);
    AtomicReference<String> approvedText = new AtomicReference<>();
    List<Stage> stages = new ArrayList<>();

    when(jobs.markProcessing(id)).thenReturn(true);
    when(jobs.get(id)).thenReturn(Optional.of(queued));
    doAnswer(invocation -> {
      stages.add(invocation.getArgument(1));
      return null;
    }).when(jobs).updateStage(eq(id), any(Stage.class));
    when(ragService.readS3Document(eq(key), any())).thenAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      java.util.function.Consumer<S3DocumentReader.ReadStage> stageUpdater = invocation.getArgument(1);
      return reader.read(key, stageUpdater);
    });
    when(screening.evaluate(any())).thenAnswer(invocation -> {
      String extracted = invocation.getArgument(0);
      pipelineEvents.add("screen");
      assertThat(extractedTextAssertion.test(extracted))
          .as("extracted text for %s: %s", filename, extracted)
          .isTrue();
      approvedText.set(extracted);
      return new DocumentRiskScreening.ScreeningResult(List.of());
    });

    worker.process(id);

    String extracted = approvedText.get();
    assertThat(extracted).isNotNull();
    verify(jobs).saveScreeningText(id, extracted);
    verify(jobs).awaitApproval(id, extracted, "[]");
    verify(ragService, never()).indexText(any(), any(), any(), any(), any());
    verify(screening).evaluate(extracted);
    if (useRealOcr) {
      assertThat(stages.indexOf(Stage.OCR)).isGreaterThanOrEqualTo(0)
          .isLessThan(stages.indexOf(Stage.SCREENING));
      assertThat(pipelineEvents).containsSubsequence("scan", "ocr", "screen");
    } else {
      assertThat(stages).doesNotContain(Stage.OCR);
      assertThat(pipelineEvents).containsSubsequence(
          isAudio ? new String[] {"scan", "transcribe", "screen"} : new String[] {"scan", "screen"});
    }
    if (isAudio) {
      verify(transcription).transcribe(filename, content);
    }
    verify(scanner).scan(content);
    verify(screening).evaluate(extracted);

    IndexingJob approved = new IndexingJob(
        id, key, null, extracted, "PROCESSING", Stage.READING, 0, null, "INDEX", WORKSPACE_ID,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null);
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(ragService.indexText(eq(key), eq(extracted), eq(WORKSPACE_ID), eq(id), any()))
        .thenReturn(new IngestResponse("synthetic-document-id", 1));

    worker.process(id);

    verify(ragService).indexText(eq(key), eq(extracted), eq(WORKSPACE_ID), eq(id), any());
    verify(jobs).complete(id, "synthetic-document-id", 1);
  }

  private static byte[] textPdf(String text) throws IOException {
    try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      PDPage page = new PDPage();
      document.addPage(page);
      try (PDPageContentStream content = new PDPageContentStream(document, page)) {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        content.newLineAtOffset(40, 740);
        content.showText(text);
        content.endText();
      }
      document.save(output);
      return output.toByteArray();
    }
  }

  private static byte[] scannedImage() throws IOException {
    BufferedImage image = new BufferedImage(1400, 240, BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = image.createGraphics();
    try {
      graphics.setColor(Color.WHITE);
      graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
      graphics.setColor(Color.BLACK);
      graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 100));
      graphics.drawString("CI " + SCAN_TEXT, 30, 165);
    } finally {
      graphics.dispose();
    }
    try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      ImageIO.write(image, "png", output);
      return output.toByteArray();
    } finally {
      image.flush();
    }
  }

  private static byte[] scannedPdf(byte[] imageBytes) throws IOException {
    try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      PDPage page = new PDPage(new PDRectangle(700, 120));
      document.addPage(page);
      BufferedImage scan = ImageIO.read(new ByteArrayInputStream(imageBytes));
      try {
        PDImageXObject image = LosslessFactory.createFromImage(document, scan);
        try (PDPageContentStream content = new PDPageContentStream(document, page)) {
          content.drawImage(image, 0, 0, 700, 120);
        }
      } finally {
        scan.flush();
      }
      document.save(output);
      return output.toByteArray();
    }
  }

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(
        GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(bytes)));
  }

  private static String normalized(String text) {
    return text.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
  }

  private static boolean tesseractSupportsEnglish() {
    String path = System.getenv().getOrDefault("PATH", "");
    for (String directory : path.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
      Path executable = Path.of(directory, "tesseract");
      if (Files.isExecutable(executable)) {
        try {
          Process process = new ProcessBuilder(executable.toString(), "--list-langs")
              .redirectErrorStream(true)
              .start();
          String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
          return process.waitFor() == 0 && output.lines().anyMatch("eng"::equals);
        } catch (IOException exception) {
          return false;
        } catch (InterruptedException exception) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
    }
    return false;
  }
}
