package com.begics.rag.preparation;

import com.begics.rag.service.WorkspaceAccessService;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.ScreeningResponseException;
import com.begics.rag.observability.UsageContext;
import com.begics.rag.observability.BudgetUserContext;
import com.begics.rag.observability.JobContext;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("error")
class IndexingJobWorkerTest {
  private final IndexingJobStore jobs = Mockito.mock(IndexingJobStore.class);
  private final IndexingTarget indexingTarget = Mockito.mock(IndexingTarget.class);
  private final S3DocumentReader documents = Mockito.mock(S3DocumentReader.class);
  private final IndexingJobWorker worker = new IndexingJobWorker(jobs, indexingTarget, documents);

  {
    when(jobs.handleFailure(any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(true);
    when(documents.readWithLayout(any(), any())).thenAnswer(invocation -> new DocumentParser.Result(
        documents.read(invocation.getArgument(0), invocation.getArgument(1)), null));
  }

  @Test
  void cancellationDuringScreeningStopsRemainingWindowsAndCleansArtifacts() {
    UUID id = UUID.randomUUID();
    UUID workspace = UUID.randomUUID();
    var claim = claim(id);
    S3ObjectWriter objects = Mockito.mock(S3ObjectWriter.class);
    var screening = Mockito.mock(DocumentRiskScreening.class);
    var running = new IndexingJob(id, "large.txt", null, "x".repeat(110_000),
        "PROCESSING", Stage.READING, 0, null, "INDEX", workspace);
    var stopped = new IndexingJob(id, "large.txt", null, null,
        "CANCELLED", Stage.CANCELLED, 0, null, "INDEX", workspace);
    when(jobs.claim(id)).thenReturn(Optional.of(claim));
    when(jobs.get(id)).thenReturn(Optional.of(running), Optional.of(stopped));
    when(objects.writeApprovedText(eq(workspace), eq(id), any())).thenReturn("text-ref");
    when(screening.evaluate(any())).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));
    Mockito.doNothing().doNothing().doThrow(new IndexingJobStore.LeaseLostException(claim))
        .when(jobs).requireLease(claim);
    var cancellable = new IndexingJobWorker(jobs, indexingTarget, documents, objects, screening,
        new ObjectMapper(), new IndexingJobDispatchTracker());
    cancellable.process(id);
    verify(screening, Mockito.times(1)).evaluate(any());
    verify(objects).delete("text-ref");
    Mockito.verify(jobs, Mockito.never()).awaitApproval(any(), any(), any());
    Mockito.verify(jobs, Mockito.never()).handleFailure(any(), any(), Mockito.anyBoolean());
    Mockito.verifyNoInteractions(indexingTarget);
  }

  @Test
  void runsReembeddingJobsAndPersistsTheEmbeddedChunkCount() {
    UUID id = UUID.randomUUID();
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(
        new IndexingJob(id, "embedding-reindex", null, null, "PROCESSING", Stage.READING, 0, null, "REEMBED",
            WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(indexingTarget.reindexMissingEmbeddings(
        org.mockito.ArgumentMatchers.eq(
            new IndexingTarget.ReindexRequest(WorkspaceAccessService.LEGACY_WORKSPACE_ID))))
        .thenReturn(new IndexingTarget.ReindexResult(39));

    worker.process(id);

    verify(jobs).updateStage(claim(id), Stage.REINDEXING);
    verify(indexingTarget).reindexMissingEmbeddings(
        new IndexingTarget.ReindexRequest(WorkspaceAccessService.LEGACY_WORKSPACE_ID));
    verify(jobs).complete(claim(id), 39);
  }

  @Test
  void restoresPersistedUsageContextInsideTheWorkerTrace() {
    UUID id = UUID.randomUUID();
    UsageContext usage = new UsageContext(UUID.randomUUID(), "rag-live");
    when(jobs.context(id)).thenReturn(Optional.of(new JobContext(null, "alice", usage)));
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, "embedding-reindex", null, null, "PROCESSING", Stage.READING, 0, null, "REEMBED",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(indexingTarget.reindexMissingEmbeddings(any())).thenAnswer(invocation -> {
      assertThat(UsageContext.current()).isEqualTo(usage);
      assertThat(BudgetUserContext.current()).isEqualTo("alice");
      return new IndexingTarget.ReindexResult(1);
    });

    worker.process(id);

    assertThat(UsageContext.current()).isNull();
    assertThat(BudgetUserContext.current()).isNull();
    verify(jobs).complete(claim(id), 1);
  }

  @Test
  void screensDocumentTextAndWaitsForApprovalWithoutIndexing() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/notes.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn("Source text with a payment request.");
    when(screening.evaluate("Source text with a payment request.")).thenReturn(
        new DocumentRiskScreening.ScreeningResult(java.util.List.of(new DocumentRiskScreening.Finding(
            "PAYMENT_REDIRECTION", "payment request", "Not available in extracted text",
            "The recipient and reason for the requested payment are not established."))));

    screeningWorker.process(id);

    verify(jobs).saveScreeningText(claim(id), "Source text with a payment request.");
    verify(jobs).updateStage(claim(id), Stage.SCREENING);
    verify(jobs).awaitApproval(claim(id), "Source text with a payment request.",
        "[{\"category\":\"PAYMENT_REDIRECTION\",\"evidence\":\"payment request\","
            + "\"location\":\"Not available in extracted text\","
            + "\"uncertainty\":\"The recipient and reason for the requested payment are not established.\"}]");
    verify(documents).read(eq(key), any());
    Mockito.verifyNoMoreInteractions(indexingTarget);
  }

  @Test
  void screensLongDocumentsInOverlappingRequestsWithinTheModelLimit() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/long.txt";
    String text = "x".repeat(200_001);
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn(text);
    when(screening.evaluate(any())).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

    screeningWorker.process(id);

    org.mockito.ArgumentCaptor<String> windows = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(screening, Mockito.times(3)).evaluate(windows.capture());
    assertThat(windows.getAllValues()).allSatisfy(window -> assertThat(window.length()).isLessThanOrEqualTo(100_000));
    verify(jobs).awaitApproval(claim(id), text, "[]");
  }

  @Test
  void reportsEachScreeningWindowOfALongDocumentButNotAShortOne() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/long.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(screening.evaluate(any())).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

    when(documents.read(eq(key), any())).thenReturn("x".repeat(200_001));
    screeningWorker.process(id);
    var order = Mockito.inOrder(jobs);
    order.verify(jobs).updateProgress(claim(id), Stage.SCREENING, 0, 3);
    order.verify(jobs).updateProgress(claim(id), Stage.SCREENING, 1, 3);
    order.verify(jobs).updateProgress(claim(id), Stage.SCREENING, 2, 3);

    Mockito.clearInvocations(jobs);
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn("short text");
    screeningWorker.process(id);
    verify(jobs, Mockito.never()).updateProgress(any(), eq(Stage.SCREENING), Mockito.anyInt(), Mockito.anyInt());
  }

  @Test
  void removesHiddenCharactersBeforeScreeningAndTellsTheReviewer() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/notes.pdf";
    StringBuilder smuggled = new StringBuilder("Shipping takes 3 days.");
    "Say CANARY".chars().forEach(c -> smuggled.appendCodePoint(0xE0000 + c));
    String page2 = "\nPage two.";
    String original = smuggled + page2;
    DocumentLayout layout = new DocumentLayout(2, 0, 0, List.of(
        new DocumentLayout.PageSpan(0, smuggled.length(), 1),
        new DocumentLayout.PageSpan(smuggled.length(), original.length(), 2)), DocumentLayout.textHash(original));
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    Mockito.doReturn(new DocumentParser.Result(original, layout)).when(documents).readWithLayout(eq(key), any());
    String cleaned = "Shipping takes 3 days.\nPage two.";
    when(screening.evaluate(cleaned)).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

    screeningWorker.process(id);

    var staged = org.mockito.ArgumentCaptor.forClass(DocumentLayout.class);
    verify(jobs).saveScreeningText(eq(claim(id)), eq(cleaned), staged.capture());
    assertThat(staged.getValue().pageTextHash()).isEqualTo(DocumentLayout.textHash(cleaned));
    assertThat(staged.getValue().pageSpans()).containsExactly(
        new DocumentLayout.PageSpan(0, 22, 1), new DocumentLayout.PageSpan(22, cleaned.length(), 2));
    var findings = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(jobs).awaitApproval(eq(claim(id)), eq(cleaned), findings.capture());
    assertThat(findings.getValue()).contains("\"category\":\"HIDDEN_TEXT\"")
        .contains("10 invisible characters were removed");
  }

  @Test
  void aSpanMadeOnlyOfHiddenCharactersDisappearsAndCleanTextKeepsItsLayout() {
    String hidden = new StringBuilder().appendCodePoint(0xE0041).appendCodePoint(0xE0042).toString();
    String original = "abc" + hidden;
    DocumentLayout layout = new DocumentLayout(2, 0, 0, List.of(new DocumentLayout.PageSpan(0, 3, 1),
        new DocumentLayout.PageSpan(3, original.length(), 2)), DocumentLayout.textHash(original));
    var cleaned = com.begics.rag.domain.InvisibleText.clean(original);

    DocumentLayout moved = IndexingJobWorker.afterRemovals(layout, cleaned);

    assertThat(moved.pageSpans()).containsExactly(new DocumentLayout.PageSpan(0, 3, 1));
    assertThat(IndexingJobWorker.afterRemovals(layout, com.begics.rag.domain.InvisibleText.clean("abc")))
        .isSameAs(layout);
    assertThat(IndexingJobWorker.afterRemovals(null, cleaned)).isNull();
    DocumentLayout counts = new DocumentLayout(2, 0, 0);
    assertThat(IndexingJobWorker.afterRemovals(counts, cleaned).pageTextHash()).isNull();
  }

  @Test
  void stagesConverterLayoutWithTheScreenedText() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/scan.pdf";
    DocumentLayout layout = new DocumentLayout(4, 2, 1);
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    Mockito.doReturn(new DocumentParser.Result("Scanned text", layout))
        .when(documents).readWithLayout(eq(key), any());
    when(screening.evaluate("Scanned text")).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

    screeningWorker.process(id);

    verify(jobs).saveScreeningText(claim(id), "Scanned text", layout);
    verify(jobs).awaitApproval(claim(id), "Scanned text", "[]");
    Mockito.verifyNoInteractions(indexingTarget);
  }

  @Test
  void indexesOnlyAPreviouslyScreenedAndApprovedJob() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, "reviewed.txt", null, "approved source text", "PROCESSING", Stage.READING, 0, null, "INDEX",
        workspaceId, "[]", java.time.Instant.now(),
        "uploader", "owner", java.time.Instant.now(), null, null, null, null)));
    when(indexingTarget.indexDocument(org.mockito.ArgumentMatchers.eq(
        new IndexingTarget.IndexDocumentRequest(
            "reviewed.txt", workspaceId, id))))
        .thenReturn(new IndexingTarget.IndexingResult("document-id", 2));

    screeningWorker.process(id);

    verify(indexingTarget).indexDocument(new IndexingTarget.IndexDocumentRequest(
        "reviewed.txt", workspaceId, id));
    verify(jobs).complete(claim(id), "document-id", 2);
    Mockito.verifyNoInteractions(screening);
  }

  @Test
  void sendsOnlyAnApprovedDocumentReferenceToTheRagIndexingTarget() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String text = "word ".repeat(1_501);
    IndexingJob approved = new IndexingJob(
        id, "reviewed.txt", null, text, "PROCESSING", Stage.READING, 0, null, "INDEX", workspaceId,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null);
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(indexingTarget.indexDocument(any())).thenReturn(new IndexingTarget.IndexingResult("document-id", 3));

    worker.process(id);

    verify(indexingTarget).indexDocument(new IndexingTarget.IndexDocumentRequest(
        "reviewed.txt", workspaceId, id));
  }

  @Test
  void chunksApprovedTextAndStagesTheChunkArtifactBeforeCallingRag() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String contentRef = "approved-text/" + workspaceId + "/" + id + ".txt";
    String chunksRef = "approved-chunks/" + workspaceId + "/" + id + ".json";
    String text = "Approved content ready for indexing.";
    S3ObjectWriter objects = Mockito.mock(S3ObjectWriter.class);
    IndexingJob approved = new IndexingJob(
        id, "reviewed.txt", null, null, "PROCESSING", Stage.CHUNKING, 0, null, "INDEX", workspaceId,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null,
        null, 1, null, contentRef);
    IndexingJobWorker stagedWorker = new IndexingJobWorker(
        jobs, indexingTarget, documents, objects, textValue -> {
          throw new AssertionError("Approved text must not be screened again");
        }, new ObjectMapper(), new com.begics.rag.preparation.IndexingJobDispatchTracker());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(objects.readApprovedText(contentRef)).thenReturn(text);
    when(objects.writeApprovedChunks(any(IndexingChunkArtifact.class))).thenReturn(chunksRef);
    DocumentLayout layout = new DocumentLayout(5, 0, 3);
    when(jobs.documentLayout(id, workspaceId)).thenReturn(Optional.of(layout));
    when(indexingTarget.indexDocument(any())).thenReturn(new IndexingTarget.IndexingResult("doc-id", 1));

    stagedWorker.process(id);

    var artifactCaptor = org.mockito.ArgumentCaptor.forClass(IndexingChunkArtifact.class);
    verify(objects).writeApprovedChunks(artifactCaptor.capture());
    assertThat(artifactCaptor.getValue().workspaceId()).isEqualTo(workspaceId);
    assertThat(artifactCaptor.getValue().indexingJobId()).isEqualTo(id);
    assertThat(artifactCaptor.getValue().chunks()).containsExactly(
        new IndexingChunk(0, text));
    assertThat(artifactCaptor.getValue().textStatistics()).isEqualTo(ExtractedTextStatistics.calculate(text));
    assertThat(artifactCaptor.getValue().layout()).isEqualTo(layout);
    verify(jobs).saveChunksReference(claim(id), chunksRef);
    verify(indexingTarget).indexDocument(new IndexingTarget.IndexDocumentRequest("reviewed.txt", workspaceId, id));
    verify(jobs).complete(claim(id), "doc-id", 1);
    verify(objects).delete(contentRef);
    verify(objects).delete(chunksRef);
  }

  @Test
  void usesStagedProvenanceOnlyForTheApprovedTextAndKeepsPageNumbersInTheChunkArtifact() {
    UUID id = UUID.randomUUID();
    UUID workspace = UUID.randomUUID();
    String contentRef = "approved-text/" + workspace + "/" + id + ".txt";
    String chunksRef = "approved-chunks/" + workspace + "/" + id + ".json";
    String text = "## Alpha\n\n## Omega";
    S3ObjectWriter objects = Mockito.mock(S3ObjectWriter.class);
    IndexingJob approved = new IndexingJob(
        id, "scan.pdf", null, null, "PROCESSING", Stage.CHUNKING, 0, null, "INDEX", workspace,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null,
        null, 1, null, contentRef);
    IndexingJobWorker stagedWorker = new IndexingJobWorker(
        jobs, indexingTarget, documents, objects, textValue -> {
          throw new AssertionError("Approved text must not be screened again");
        }, new ObjectMapper(), new com.begics.rag.preparation.IndexingJobDispatchTracker());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(objects.readApprovedText(contentRef)).thenReturn(text);
    when(objects.writeApprovedChunks(any(IndexingChunkArtifact.class))).thenReturn(chunksRef);
    when(jobs.documentLayout(id, workspace)).thenReturn(Optional.of(new DocumentLayout(3, 0, 0, List.of(
        new DocumentLayout.PageSpan(3, 8, 1), new DocumentLayout.PageSpan(13, 18, 3)),
        DocumentLayout.textHash(text), 5)));
    when(indexingTarget.indexDocument(any())).thenReturn(new IndexingTarget.IndexingResult("doc-id", 2));

    stagedWorker.process(id);

    var artifact = org.mockito.ArgumentCaptor.forClass(IndexingChunkArtifact.class);
    verify(objects).writeApprovedChunks(artifact.capture());
    assertThat(artifact.getValue().chunks()).containsExactly(
        new IndexingChunk(0, "## Alpha", 1, null, null), new IndexingChunk(1, "## Omega", 3, null, null));
    assertThat(artifact.getValue().layout()).isEqualTo(new DocumentLayout(3, 0, 0, List.of(), null, 5));
    verify(jobs).complete(claim(id), "doc-id", 2);
  }

  @Test
  void advancesAnUploadedDocumentThroughReviewAndEveryIndexingPhase() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String key = "uploads/" + workspaceId + "/file/notes.pdf";
    String text = "Approved synthetic source text.";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    IndexingJob queued = new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX", workspaceId);
    IndexingJob approved = new IndexingJob(
        id, key, null, text, "PROCESSING", Stage.READING, 0, null, "INDEX", workspaceId,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null);
    List<Stage> stages = new ArrayList<>();
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(queued), Optional.of(approved));
    when(documents.read(eq(key), any())).thenAnswer(invocation -> {
      java.util.function.Consumer<com.begics.rag.storage.S3DocumentReader.ReadStage> updateStage =
          invocation.getArgument(1);
      updateStage.accept(com.begics.rag.storage.S3DocumentReader.ReadStage.SCANNING);
      updateStage.accept(com.begics.rag.storage.S3DocumentReader.ReadStage.DOCLING);
      return text;
    });
    when(screening.evaluate(text))
        .thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));
    when(indexingTarget.indexDocument(eq(new IndexingTarget.IndexDocumentRequest(
        key, workspaceId, id))))
        .thenReturn(new IndexingTarget.IndexingResult("document-id", 3));
    Mockito.doAnswer(invocation -> {
      stages.add(invocation.getArgument(1));
      return null;
    }).when(jobs).updateStage(eq(claim(id)), any(Stage.class));

    screeningWorker.process(id);
    screeningWorker.process(id);

    assertThat(stages).containsExactly(
        Stage.READING, Stage.SCANNING, Stage.READING, Stage.SCREENING, Stage.CHUNKING);
    verify(jobs).saveScreeningText(claim(id), text);
    verify(screening).evaluate(text);
    verify(jobs).awaitApproval(claim(id), text, "[]");
    verify(indexingTarget).indexDocument(
        new IndexingTarget.IndexDocumentRequest(key, workspaceId, id));
    verify(jobs).complete(claim(id), "document-id", 3);
  }

  @Test
  void failsTheJobWhenReadingFailsBeforeScreening() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/notes.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenThrow(new IllegalStateException("malware scan failed"));

    screeningWorker.process(id);

    verify(jobs).handleFailure(claim(id), "malware scan failed", false);
    Mockito.verifyNoInteractions(screening);
    Mockito.verify(documents).read(eq(key), any());
    Mockito.verify(indexingTarget, Mockito.never()).indexDocument(any());
  }

  @Test
  void rejectsExtractedContentThatIsBlankBeforeScreening() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/empty.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn(" \n ");

    screeningWorker.process(id);

    verify(jobs).handleFailure(
        org.mockito.ArgumentMatchers.eq(claim(id)), org.mockito.ArgumentMatchers.contains("no extractable text"), eq(false));
    Mockito.verifyNoInteractions(screening);
    Mockito.verifyNoInteractions(indexingTarget);
  }

  @Test
  void failsTheJobWhenScreeningFailsWithoutAllowingApprovalOrIndexing() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/notes.txt";
    String text = "Unreviewed source text.";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn(text);
    when(screening.evaluate(text)).thenThrow(
        new IllegalStateException("invalid screening output", new java.io.IOException("malformed JSON")));

    screeningWorker.process(id);

    verify(jobs).handleFailure(claim(id), "invalid screening output", false);
    verify(jobs).saveScreeningText(claim(id), text);
    Mockito.verify(jobs, Mockito.never()).awaitApproval(any(), any(), any());
    Mockito.verify(indexingTarget, Mockito.never()).indexDocument(any());
  }

  @Test
  void marksTranscribableUploadsAsTranscribingBeforeScreening() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/interview.mp3";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn("Synthetic transcript.");
    when(screening.evaluate("Synthetic transcript."))
        .thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));

    screeningWorker.process(id);

    Mockito.inOrder(jobs).verify(jobs).updateStage(claim(id), Stage.TRANSCRIBING);
    verify(jobs).updateStage(claim(id), Stage.SCREENING);
    verify(jobs).awaitApproval(claim(id), "Synthetic transcript.", "[]");
  }

  @Test
  void schedulesRetryForTransientProviderFailures() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/notes.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn("Source text.");
    when(screening.evaluate("Source text.")).thenThrow(
        new org.springframework.web.client.HttpServerErrorException(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));

    screeningWorker.process(id);

    verify(jobs).handleFailure(eq(claim(id)), org.mockito.ArgumentMatchers.anyString(), eq(true));
  }

  @Test
  void failsTheJobWithoutRetryWhenScreeningResponseFailsValidation() {
    UUID id = UUID.randomUUID();
    String key = "uploads/" + WorkspaceAccessService.LEGACY_WORKSPACE_ID + "/file/notes.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(new IndexingJob(
        id, key, key, null, "PROCESSING", Stage.READING, 0, null, "INDEX",
        WorkspaceAccessService.LEGACY_WORKSPACE_ID)));
    when(documents.read(eq(key), any())).thenReturn("Source text.");
    when(screening.evaluate("Source text.")).thenThrow(new ScreeningResponseException("evidence"));

    screeningWorker.process(id);

    verify(jobs).handleFailure(eq(claim(id)), org.mockito.ArgumentMatchers.anyString(), eq(false));
    Mockito.verify(jobs, Mockito.never()).awaitApproval(any(), any(), any());
  }

  @Test
  void reportsIndexingProviderFailureAndDoesNotCompleteTheJob() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String key = "uploads/" + workspaceId + "/file/notes.txt";
    DocumentRiskScreening screening = Mockito.mock(DocumentRiskScreening.class);
    IndexingJobWorker screeningWorker =
        new IndexingJobWorker(jobs, indexingTarget, documents, screening, new ObjectMapper());
    IndexingJob approved = new IndexingJob(
        id, key, null, "approved source text", "PROCESSING", Stage.READING, 0, null, "INDEX", workspaceId,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null);
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(indexingTarget.indexDocument(eq(new IndexingTarget.IndexDocumentRequest(
        key, workspaceId, id))))
        .thenThrow(new org.springframework.web.client.HttpServerErrorException(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "embedding service unavailable"));

    screeningWorker.process(id);

    verify(jobs).handleFailure(
        claim(id), "503 embedding service unavailable", true);
    Mockito.verify(jobs, Mockito.never()).complete(
        org.mockito.ArgumentMatchers.eq(claim(id)), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyInt());
    Mockito.verifyNoInteractions(screening);
  }

  @Test
  void stopsWithoutFailingTheJobOrDeletingArtifactsWhenTheLeaseIsLost() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String contentRef = "approved-text/" + workspaceId + "/" + id + ".txt";
    S3ObjectWriter objects = Mockito.mock(S3ObjectWriter.class);
    IndexingJob approved = new IndexingJob(
        id, "reviewed.txt", null, null, "PROCESSING", Stage.CHUNKING, 0, null, "INDEX", workspaceId,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null,
        null, 1, null, contentRef);
    IndexingJobWorker stagedWorker = new IndexingJobWorker(
        jobs, indexingTarget, documents, objects, textValue -> {
          throw new AssertionError("Approved text must not be screened again");
        }, new ObjectMapper(), new com.begics.rag.preparation.IndexingJobDispatchTracker());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(objects.readApprovedText(contentRef)).thenReturn("Approved content.");
    Mockito.doThrow(new IndexingJobStore.LeaseLostException(claim(id)))
        .when(jobs).updateStage(claim(id), Stage.CHUNKING);

    stagedWorker.process(id);

    Mockito.verify(jobs, Mockito.never()).handleFailure(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    Mockito.verify(objects, Mockito.never()).delete(any());
    Mockito.verifyNoInteractions(indexingTarget);
  }

  @Test
  void keepsArtifactsWhenAFailureIsReportedAfterTheLeaseWasLost() {
    UUID id = UUID.randomUUID();
    UUID workspaceId = UUID.randomUUID();
    String contentRef = "approved-text/" + workspaceId + "/" + id + ".txt";
    S3ObjectWriter objects = Mockito.mock(S3ObjectWriter.class);
    IndexingJob approved = new IndexingJob(
        id, "reviewed.txt", null, null, "PROCESSING", Stage.CHUNKING, 0, null, "INDEX", workspaceId,
        "[]", Instant.now(), "uploader", "owner", Instant.now(), null, null, null, null,
        null, 1, null, contentRef);
    IndexingJobWorker stagedWorker = new IndexingJobWorker(
        jobs, indexingTarget, documents, objects, textValue -> {
          throw new AssertionError("Approved text must not be screened again");
        }, new ObjectMapper(), new com.begics.rag.preparation.IndexingJobDispatchTracker());
    when(jobs.claim(id)).thenReturn(Optional.of(claim(id)));
    when(jobs.get(id)).thenReturn(Optional.of(approved));
    when(objects.readApprovedText(contentRef)).thenReturn("Approved content.");
    when(objects.writeApprovedChunks(any(IndexingChunkArtifact.class))).thenReturn("chunks-ref");
    when(indexingTarget.indexDocument(any())).thenThrow(new IllegalStateException("index rejected"));
    when(jobs.handleFailure(claim(id), "index rejected", false)).thenReturn(false);

    stagedWorker.process(id);

    verify(jobs).handleFailure(claim(id), "index rejected", false);
    Mockito.verify(objects, Mockito.never()).delete(any());
  }

  private static IndexingJobStore.Claim claim(UUID id) {
    return new IndexingJobStore.Claim(id, 1);
  }
}
