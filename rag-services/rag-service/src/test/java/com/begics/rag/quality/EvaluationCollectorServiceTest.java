package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.service.RagService;
import com.begics.rag.service.QueryExecutionResult;
import com.begics.rag.service.WorkspaceAccessService;
import java.io.File;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvaluationCollectorServiceTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final long WAIT_MS = 10_000;

  private final EvaluationDatasetCatalog catalog = Mockito.mock(EvaluationDatasetCatalog.class);
  private final EvaluationRunStore store = Mockito.mock(EvaluationRunStore.class);
  private final RagasEvaluationClient ragas = Mockito.mock(RagasEvaluationClient.class);
  private final DocumentUploadService uploads = Mockito.mock(DocumentUploadService.class);
  private final IndexingJobService indexing = Mockito.mock(IndexingJobService.class);
  private final RagService rag = Mockito.mock(RagService.class);
  private final WorkspaceAccessService workspaces = Mockito.mock(WorkspaceAccessService.class);
  private final EvaluationCollectorService service = new EvaluationCollectorService(
      catalog, store, ragas, uploads, indexing, rag, workspaces, JSON);

  private final UUID runId = UUID.randomUUID();
  private final UUID requested = UUID.randomUUID();
  private final UUID collection = UUID.randomUUID();

  @org.junit.jupiter.api.BeforeEach
  void workspaceFactory() {
    when(store.createTemporaryWorkspace(any(), any(), any())).thenAnswer(call ->
        call.<java.util.function.Supplier<UUID>>getArgument(2).get());
  }

  @org.junit.jupiter.api.AfterEach
  void stopWorker() {
    service.stop();
  }

  private static EvaluationDatasetCatalog.DatasetSummary summary(
      String id, EvaluationDatasetCatalog.Mode mode, boolean available) {
    return new EvaluationDatasetCatalog.DatasetSummary(id, id, mode, 1, 1, available);
  }

  private static EvaluationRunStore.RunSummary run(UUID id, String dataset, EvaluationDatasetCatalog.Mode mode) {
    return new EvaluationRunStore.RunSummary(id, UUID.randomUUID(), dataset, mode, "QUEUED", Instant.now(),
        null, null, 0, 0, null, null, null, null, null, null, null);
  }

  private static ApiModels.IndexingJobResponse job(String status) {
    return new ApiModels.IndexingJobResponse(UUID.randomUUID(), "key", status, "STAGE", 0, null, "INDEX");
  }

  private void prepareRun(String dataset, EvaluationDatasetCatalog.Mode mode,
                          EvaluationDatasetCatalog.LoadedDataset loaded) {
    when(catalog.list()).thenReturn(List.of(summary(dataset, mode, true)));
    when(catalog.load(dataset)).thenReturn(loaded);
    when(store.create(eq(requested), eq("alice"), eq(dataset), eq(mode))).thenReturn(run(runId, dataset, mode));
    when(workspaces.createForSubject(eq("alice"), anyString()))
        .thenReturn(new WorkspaceAccessService.Workspace(collection, "Evaluation run", "OWNER"));
    when(uploads.upload(any(MultipartFile.class), eq(collection), eq("alice")))
        .thenReturn(new ApiModels.UploadResponse("workspaces/key", "doc.txt", "text/plain", 1, true));
    when(indexing.enqueueS3(any(), eq(collection), eq("alice"))).thenReturn(job("QUEUED"));
    awaitingThenCompleted();
  }

  /** Each document waits for approval, then for completion: the statuses alternate. */
  private void awaitingThenCompleted() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    when(indexing.get(any(), eq(collection))).thenAnswer(call ->
        job(calls.getAndIncrement() % 2 == 0 ? "AWAITING_APPROVAL" : "COMPLETED"));
  }

  private void answers(String answer, String... excerpts) {
    var sources = java.util.Arrays.stream(excerpts)
        .map(excerpt -> new ApiModels.SourceReference("doc", "doc.txt", 1, excerpt)).toList();
    when(rag.execute(any())).thenReturn(new QueryExecutionResult(new ApiModels.QueryResponse(
        answer, sources, new ApiModels.ExecutionMetadata("answer-model", null, null, false)),
        QueryExecutionResult.Outcome.ANSWERED));
  }

  private static EvaluationDatasetCatalog.LoadedDataset golden(
      List<EvaluationDatasetCatalog.Document> documents, EvaluationDatasetCatalog.Question... questions) {
    return new EvaluationDatasetCatalog.LoadedDataset("golden1", EvaluationDatasetCatalog.Mode.GOLDEN,
        documents, List.of(questions), List.of(), "sha-golden");
  }

  private static EvaluationDatasetCatalog.Document document(String name, String type) {
    return new EvaluationDatasetCatalog.Document(name, "text".getBytes(), type);
  }

  private static EvaluationDatasetCatalog.Question question(
      String id, boolean negative, String... required) {
    return new EvaluationDatasetCatalog.Question(id, "Question " + id + "?", "reference", "doc.txt",
        negative, List.of(required));
  }

  @Test
  void countsFirstMatchingCitationAndIncludesMissesButNotUnlabelledQuestions() {
    var metrics = new EvaluationRetrievalMetrics();
    metrics.observe(null, List.of());
    assertThat(metrics.report(JSON).has("mrr")).isFalse();
    metrics.observe("a.txt", List.of(
        new ApiModels.SourceReference("1", "other-a.txt", 1, "other"),
        new ApiModels.SourceReference("2", "uploads/id/a.txt", 1, "match"),
        new ApiModels.SourceReference("2", "uploads/id/a.txt", 2, "match")));
    metrics.observe("b.txt", List.of());
    assertThat(metrics.report(JSON).path("hit_rate").asDouble()).isEqualTo(0.5);
    assertThat(metrics.report(JSON).path("mrr").asDouble()).isEqualTo(0.25);
  }

  @Test
  void retriesEveryOutstandingUploadEvenIfTheFirstFails() {
    var awaiting = job("AWAITING_APPROVAL");
    when(indexing.recent(collection)).thenReturn(List.of(awaiting), List.of());
    when(store.claimCleanup()).thenReturn(List.of(new EvaluationRunStore.PendingWorkspace(collection, "alice")));
    when(store.uploads(collection)).thenReturn(List.of("one", "two"), List.of("one"));
    doThrow(new IllegalStateException("temporary")).doNothing().when(uploads).delete("one", collection, "alice");
    service.retryCleanup();
    verify(indexing).cancel(awaiting.id(), collection);
    verify(uploads).delete("two", collection, "alice");
    verify(store, never()).deleteWorkspace(collection);
    service.retryCleanup();
    verify(uploads, times(2)).delete("one", collection, "alice");
    verify(store).deleteWorkspace(collection);
  }

  @Test
  void affirmativeAnswerIsNotAnAbstention() {
    prepareRun("golden1", EvaluationDatasetCatalog.Mode.GOLDEN,
        golden(List.of(), question("q1", true)));
    answers("The indexed sources confirm the fee is $900.");
    service.start("alice", requested, "golden1", true);
    verify(store, timeout(WAIT_MS)).addRecord(eq(runId), eq("golden1"), eq("q1"),
        eq("GOLDEN"), eq(false), any(), any());
  }

  @Test
  void isolatesTwoDatasetsAndStoresOneDigest() {
    var mode = EvaluationDatasetCatalog.Mode.GOLDEN;
    when(catalog.list()).thenReturn(List.of(summary("all", EvaluationDatasetCatalog.Mode.ALL, true),
        summary("a", mode, true), summary("b", mode, true)));
    for (String id : List.of("a", "b")) {
      when(catalog.load(id)).thenReturn(new EvaluationDatasetCatalog.LoadedDataset(id, mode,
          List.of(), List.of(question("q", false, "yes")), List.of(), id.repeat(64)));
    }
    when(store.create(any(), any(), any(), any())).thenReturn(run(runId, "all", EvaluationDatasetCatalog.Mode.ALL));
    when(workspaces.createForSubject(eq("alice"), anyString())).thenAnswer(call ->
        new WorkspaceAccessService.Workspace(UUID.randomUUID(), "temporary", "OWNER"));
    answers("yes");
    service.start("alice", requested, "all", true);
    verify(store, timeout(WAIT_MS)).complete(eq(runId), any(), isNull());
    verify(store).start(eq(runId), eq(2), anyString(), org.mockito.ArgumentMatchers.matches("[a-f0-9]{64}"));
    verify(workspaces, times(2)).createForSubject(eq("alice"), anyString());
  }

  @Test
  void refusesAnUnconfirmedPaidRunAndUnknownDatasets() {
    when(catalog.list()).thenReturn(List.of(summary("golden1", EvaluationDatasetCatalog.Mode.GOLDEN, true)));

    assertThatThrownBy(() -> service.start("alice", requested, "golden1", false))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("explicitly confirmed");
    assertThatThrownBy(() -> service.start("alice", requested, "missing", true))
        .isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown evaluation dataset");
    verify(store, never()).create(any(), any(), any(), any());
  }

  @Test
  void delegatesDatasetAndRunLookups() {
    var datasets = List.of(summary("golden1", EvaluationDatasetCatalog.Mode.GOLDEN, true));
    var runs = List.of(run(runId, "golden1", EvaluationDatasetCatalog.Mode.GOLDEN));
    when(catalog.list()).thenReturn(datasets);
    when(store.list(requested)).thenReturn(runs);
    when(store.get(requested, runId)).thenReturn(runs.getFirst());

    assertThat(service.datasets()).isSameAs(datasets);
    assertThat(service.list(requested)).isSameAs(runs);
    assertThat(service.get(requested, runId)).isSameAs(runs.getFirst());
  }

  @Test
  void scoresGoldenAnswersAndCleansUpTheCollectionWorkspace() throws Exception {
    prepareRun("golden1", EvaluationDatasetCatalog.Mode.GOLDEN, golden(
        List.of(document("a.pdf", null), document("b.csv", ""), document("c.png", null),
            document("d.txt", null), document("e.bin", "application/custom")),
        question("q1", false, "Zurich", "2024"),
        question("q2", false, "missing fact"),
        question("q3", true)));
    var answer = new String[] {"Zurich in 2024", "Something else", "It is not stated in the sources"};
    var next = new int[] {0};
    when(rag.execute(any())).thenAnswer(call -> new QueryExecutionResult(new ApiModels.QueryResponse(
        answer[next[0]++], List.of(), new ApiModels.ExecutionMetadata("answer-model", null, null, false)),
        next[0] == 3 ? QueryExecutionResult.Outcome.NO_EVIDENCE : QueryExecutionResult.Outcome.ANSWERED));

    var started = service.start("alice", requested, "golden1", true);

    assertThat(started.id()).isEqualTo(runId);
    var report = ArgumentCaptor.forClass(JsonNode.class);
    verify(store, timeout(WAIT_MS)).complete(eq(runId), report.capture(), isNull());
    assertThat(report.getValue().path("golden").path("passed").asInt()).isEqualTo(2);
    assertThat(report.getValue().path("golden").path("failed").asInt()).isEqualTo(1);
    assertThat(report.getValue().has("ragas")).isFalse();
    verify(store).start(eq(runId), eq(3), anyString(), eq("sha-golden"));
    verify(store).scoring(runId, "answer-model");
    verify(store).addRecord(eq(runId), eq("golden1"), eq("q1"), eq("GOLDEN"), eq(true), any(), any());
    verify(store).addRecord(eq(runId), eq("golden1"), eq("q2"), eq("GOLDEN"), eq(false), any(), any());
    verify(store).addRecord(eq(runId), eq("golden1"), eq("q3"), eq("GOLDEN"), eq(true), any(), any());
    verify(ragas, never()).start(any(), any(), any());
    verify(indexing, times(5)).approve(any(), eq(collection), eq("alice"));

    var files = ArgumentCaptor.forClass(MultipartFile.class);
    verify(uploads, times(5)).upload(files.capture(), eq(collection), eq("alice"));
    assertThat(files.getAllValues()).extracting(MultipartFile::getContentType).containsExactly(
        "application/pdf", "text/csv", "image/png", "text/plain", "application/custom");
    var first = files.getAllValues().getFirst();
    assertThat(first.getName()).isEqualTo("a.pdf");
    assertThat(first.getOriginalFilename()).isEqualTo("a.pdf");
    assertThat(first.isEmpty()).isFalse();
    assertThat(first.getSize()).isEqualTo(4);
    assertThat(first.getBytes()).isEqualTo("text".getBytes());
    assertThat(first.getInputStream().readAllBytes()).isEqualTo("text".getBytes());
    File target = File.createTempFile("evaluation-file", ".bin");
    try {
      first.transferTo(target);
      assertThat(Files.readAllBytes(target.toPath())).isEqualTo("text".getBytes());
    } finally {
      Files.deleteIfExists(target.toPath());
    }

    verify(uploads, timeout(WAIT_MS).times(5)).delete("workspaces/key", collection, "alice");
    verify(store, timeout(WAIT_MS)).deleteWorkspace(collection);
  }

  @Test
  void collectsRagasContextsAndAddsTheScoringReport() throws Exception {
    var prepared = JSON.readTree("{\"user_input\":\"prepared?\",\"response\":\"r\","
        + "\"retrieved_contexts\":[\"c\"],\"reference\":\"ref\"}");
    prepareRun("ragas1", EvaluationDatasetCatalog.Mode.RAGAS,
        new EvaluationDatasetCatalog.LoadedDataset("ragas1", EvaluationDatasetCatalog.Mode.RAGAS,
            List.of(document("doc.txt", "text/plain")), List.of(question("q1", false)),
            List.of(prepared), "sha-ragas"));
    answers("The answer", "first excerpt", "  ", "second excerpt");
    UUID jobId = UUID.randomUUID();
    when(ragas.start(eq(collection), eq("ragas1"), any()))
        .thenReturn(JSON.readTree("{\"id\":\"" + jobId + "\"}"));
    when(ragas.get(collection, jobId)).thenReturn(JSON.readTree(
        "{\"status\":\"COMPLETED\",\"report\":{\"evaluator_model\":\"judge\",\"faithfulness\":0.8}}"));

    service.start("alice", requested, "ragas1", true);

    var report = ArgumentCaptor.forClass(JsonNode.class);
    verify(store, timeout(WAIT_MS)).complete(eq(runId), report.capture(), eq("judge"));
    assertThat(report.getValue().path("ragas").path("faithfulness").asDouble()).isEqualTo(0.8);
    var records = ArgumentCaptor.forClass(List.class);
    verify(ragas).start(eq(collection), eq("ragas1"), records.capture());
    assertThat(records.getValue()).hasSize(2);
    @SuppressWarnings("unchecked")
    JsonNode collected = ((List<JsonNode>) records.getValue()).get(1);
    assertThat(collected.path("retrieved_contexts")).hasSize(2);
    assertThat(collected.path("reference").asText()).isEqualTo("reference");
    verify(store).addRecord(eq(runId), eq("ragas1"), eq("record-1"), eq("RAGAS"), isNull(), any(), any());
    verify(store).addRecord(eq(runId), eq("ragas1"), eq("q1"), eq("RAGAS"), isNull(), any(), any());
  }

  @Test
  void failsTheRunWhenRagasScoringFails() throws Exception {
    prepareRun("ragas1", EvaluationDatasetCatalog.Mode.RAGAS,
        new EvaluationDatasetCatalog.LoadedDataset("ragas1", EvaluationDatasetCatalog.Mode.RAGAS,
            List.of(), List.of(question("q1", false)), List.of(), "sha"));
    answers("The answer", "an excerpt");
    UUID jobId = UUID.randomUUID();
    when(ragas.start(any(), any(), any())).thenReturn(JSON.readTree("{\"id\":\"" + jobId + "\"}"));
    when(ragas.get(collection, jobId)).thenReturn(JSON.readTree("{\"status\":\"FAILED\",\"error\":\"boom\"}"));

    service.start("alice", requested, "ragas1", true);

    var failure = ArgumentCaptor.forClass(Throwable.class);
    verify(store, timeout(WAIT_MS)).fail(eq(runId), failure.capture());
    assertThat(failure.getValue()).isInstanceOf(IllegalStateException.class)
        .hasMessage("RAGAS scoring failed: boom");
    verify(store, never()).complete(any(), any(), any());
    verify(store, timeout(WAIT_MS)).deleteWorkspace(collection);
  }

  @Test
  void failsTheRunWhenRagasCaseHasNoRetrievedContext() {
    prepareRun("ragas1", EvaluationDatasetCatalog.Mode.RAGAS,
        new EvaluationDatasetCatalog.LoadedDataset("ragas1", EvaluationDatasetCatalog.Mode.RAGAS,
            List.of(), List.of(question("q1", false)), List.of(), "sha"));
    answers("The answer", " ");

    service.start("alice", requested, "ragas1", true);

    var failure = ArgumentCaptor.forClass(Throwable.class);
    verify(store, timeout(WAIT_MS)).fail(eq(runId), failure.capture());
    assertThat(failure.getValue()).hasMessage("No retrieved context for RAGAS case q1");
    verify(ragas, never()).start(any(), any(), any());
  }

  @Test
  void failsTheRunWhenAnIndexingJobFailsAndStillRemovesUploads() {
    prepareRun("golden1", EvaluationDatasetCatalog.Mode.GOLDEN,
        golden(List.of(document("doc.txt", "text/plain")), question("q1", false, "x")));
    when(indexing.get(any(), eq(collection))).thenReturn(job("FAILED"));

    service.start("alice", requested, "golden1", true);

    var failure = ArgumentCaptor.forClass(Throwable.class);
    verify(store, timeout(WAIT_MS)).fail(eq(runId), failure.capture());
    assertThat(failure.getValue()).hasMessage("Indexing job failed: FAILED");
    verify(uploads, timeout(WAIT_MS)).delete("workspaces/key", collection, "alice");
    verify(store, timeout(WAIT_MS)).deleteWorkspace(collection);
    verify(rag, never()).execute(any());
  }

  @Test
  void runsEveryAvailableDatasetForAllAndSurvivesCleanupFailure() {
    when(catalog.list()).thenReturn(List.of(
        summary("all", EvaluationDatasetCatalog.Mode.ALL, true),
        summary("golden1", EvaluationDatasetCatalog.Mode.GOLDEN, true),
        summary("ragas1", EvaluationDatasetCatalog.Mode.RAGAS, false)));
    when(catalog.load("golden1")).thenReturn(golden(List.of(document("doc.txt", "text/plain")),
        question("q1", false, "yes")));
    when(store.create(any(), any(), eq("all"), eq(EvaluationDatasetCatalog.Mode.ALL)))
        .thenReturn(run(runId, "all", EvaluationDatasetCatalog.Mode.ALL));
    when(workspaces.createForSubject(eq("alice"), anyString()))
        .thenReturn(new WorkspaceAccessService.Workspace(collection, "Evaluation run", "OWNER"));
    when(uploads.upload(any(MultipartFile.class), eq(collection), eq("alice")))
        .thenReturn(new ApiModels.UploadResponse("workspaces/key", "doc.txt", "text/plain", 1, true));
    when(indexing.enqueueS3(any(), eq(collection), eq("alice"))).thenReturn(job("QUEUED"));
    awaitingThenCompleted();
    answers("yes");
    doThrow(new IllegalStateException("cleanup broke")).when(uploads).delete(any(), any(), any());

    service.start("alice", requested, "all", true);

    verify(store, timeout(WAIT_MS)).complete(eq(runId), any(), isNull());
    verify(catalog, never()).load("ragas1");
    verify(uploads, timeout(WAIT_MS)).delete("workspaces/key", collection, "alice");
    verify(store, never()).deleteWorkspace(collection);
  }
}
