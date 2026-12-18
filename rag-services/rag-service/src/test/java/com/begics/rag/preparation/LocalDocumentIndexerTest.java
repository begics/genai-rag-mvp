package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget.IndexDocumentRequest;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.contract.IndexingTarget.ReindexRequest;
import com.begics.rag.domain.TextStatistics;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexedChunkStore;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.IndexingJob;
import com.begics.rag.store.IndexingJobStore.Stage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class LocalDocumentIndexerTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final UUID JOB = UUID.randomUUID();
  private static final String CHUNKS_REF = "workspaces/chunks.json";

  private IndexingJobStore jobs;
  private S3ObjectWriter objects;
  private EmbeddingModel models;
  private IndexedChunkStore store;
  private LocalDocumentIndexer indexer;

  @BeforeEach
  void setUp() {
    jobs = mock(IndexingJobStore.class);
    objects = mock(S3ObjectWriter.class);
    models = mock(EmbeddingModel.class);
    when(models.modelId()).thenReturn("model-a");
    store = mock(IndexedChunkStore.class);
    indexer = new LocalDocumentIndexer(jobs, objects, models, store, TraceOperations.noop());
  }

  @Test
  void cancellationBeforeSavingPreventsPersistingEmbeddings() {
    approvedJob(CHUNKS_REF, Instant.now());
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(
        new IndexingChunkArtifact(WORKSPACE, JOB, List.of(new IndexingChunk(0, "text"))));
    when(models.embedAll(anyList())).thenReturn(vectors(1));
    org.mockito.Mockito.doThrow(new IndexingJobStore.LeaseLostException(new IndexingJobStore.Claim(JOB, 0)))
        .when(jobs).updateStage(any(), eq(Stage.SAVING));
    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    org.mockito.Mockito.verifyNoInteractions(store);
  }

  @Test
  void cancellationStopsBetweenEmbeddingBatches() {
    approvedJob(CHUNKS_REF, Instant.now());
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(
        new IndexingChunkArtifact(WORKSPACE, JOB,
            IntStream.range(0, 150).mapToObj(i -> new IndexingChunk(i, "chunk " + i)).toList()));
    when(models.embedAll(anyList())).thenAnswer(call -> vectors(call.getArgument(0, List.class).size()));
    org.mockito.Mockito.doNothing().doThrow(
        new IndexingJobStore.LeaseLostException(new IndexingJobStore.Claim(JOB, 0)))
        .when(jobs).updateProgress(any(), eq(Stage.EMBEDDING), org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyInt());
    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IndexingJobStore.LeaseLostException.class);
    verify(models, times(1)).embedAll(anyList());
    org.mockito.Mockito.verifyNoInteractions(store);
  }

  @Test
  void reportsHowManyChunksAreEmbeddedBeforeEachBatchAndThenMovesToSaving() {
    approvedJob(CHUNKS_REF, Instant.now());
    List<IndexingChunk> chunks = IntStream.range(0, 150).mapToObj(i -> new IndexingChunk(i, "chunk " + i)).toList();
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB))
        .thenReturn(new IndexingChunkArtifact(WORKSPACE, JOB, chunks));
    when(models.embedAll(anyList())).thenAnswer(call -> vectors(call.getArgument(0, List.class).size()));
    when(store.saveChunks(eq(WORKSPACE), eq("a.pdf"), anyList(), anyList(), eq("model-a"), eq(JOB), any(), any()))
        .thenReturn("doc-1");

    indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB));

    var order = org.mockito.Mockito.inOrder(jobs);
    order.verify(jobs).updateProgress(any(), eq(Stage.EMBEDDING), eq(0), eq(150));
    order.verify(jobs).updateProgress(any(), eq(Stage.EMBEDDING), eq(100), eq(150));
    order.verify(jobs).updateStage(any(), eq(Stage.SAVING));
    verify(jobs, org.mockito.Mockito.never()).updateStage(any(), eq(Stage.EMBEDDING));
  }

  @Test
  void embedsApprovedChunksInBatchesAndStoresThem() {
    approvedJob(CHUNKS_REF, Instant.now());
    List<IndexingChunk> chunks = IntStream.range(0, 150).mapToObj(i -> new IndexingChunk(i, "chunk " + i)).toList();
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB))
        .thenReturn(new IndexingChunkArtifact(WORKSPACE, JOB, chunks));
    when(models.embedAll(anyList())).thenAnswer(call -> vectors(call.getArgument(0, List.class).size()));
    when(store.saveChunks(eq(WORKSPACE), eq("a.pdf"), anyList(), anyList(), eq("model-a"), eq(JOB), any(), any()))
        .thenReturn("doc-1");

    var result = indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB));

    assertThat(result.documentId()).isEqualTo("doc-1");
    assertThat(result.chunks()).isEqualTo(150);
    verify(models, times(2)).embedAll(anyList());
  }

  @Test
  void persistsStatisticsAlongsideApprovedChunks() {
    approvedJob(CHUNKS_REF, Instant.now());
    TextStatistics stats = new TextStatistics(10, 7, 2);
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(new IndexingChunk(0, "test")), stats));
    when(models.embedAll(anyList())).thenReturn(vectors(1));
    when(store.saveChunks(eq(WORKSPACE), eq("a.pdf"), anyList(), anyList(), eq("model-a"), eq(JOB), eq(stats), any()))
        .thenReturn("doc-1");

    assertThat(indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)).documentId())
        .isEqualTo("doc-1");
    verify(store).saveChunks(eq(WORKSPACE), eq("a.pdf"), anyList(), anyList(), eq("model-a"), eq(JOB), eq(stats), any());
  }

  @Test
  void preservesApprovedPageNumbersWhenPersistingChunks() {
    approvedJob(CHUNKS_REF, Instant.now());
    var layout = new com.begics.rag.domain.DocumentLayout(3, 0, 0);
    List<IndexingChunk> chunks = List.of(
        new IndexingChunk(0, "page one", 1, null, null), new IndexingChunk(1, "page three", 3, null, null));
    var stored = List.of(new IndexedChunkStore.StoredChunk("page one", 1),
        new IndexedChunkStore.StoredChunk("page three", 3));
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB))
        .thenReturn(new IndexingChunkArtifact(WORKSPACE, JOB, chunks, null, layout));
    when(models.embedAll(anyList())).thenReturn(vectors(2));
    when(store.saveChunks(eq(WORKSPACE), eq("a.pdf"), eq(stored), anyList(), eq("model-a"), eq(JOB),
        any(), eq(layout))).thenReturn("doc-1");

    assertThat(indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)).chunks()).isEqualTo(2);
    verify(store).saveChunks(eq(WORKSPACE), eq("a.pdf"), eq(stored), anyList(), eq("model-a"), eq(JOB),
        any(), eq(layout));
  }

  @Test
  void embedsEnrichedTextButPersistsTheOriginalSourcePassage() {
    approvedJob(CHUNKS_REF, Instant.now());
    IndexingChunk chunk = new IndexingChunk(0, "Original passage.", 1, null, null,
        "Q: Why was it approved?\nA: It contains a supported fact.");
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(chunk)));
    when(models.embedAll(List.of(chunk.searchableContent()))).thenReturn(vectors(1));
    when(store.saveChunks(eq(WORKSPACE), eq("a.pdf"), eq(List.of(new IndexedChunkStore.StoredChunk(
        "Original passage.",
        "Q: Why was it approved?\nA: It contains a supported fact.",
        1))), anyList(), eq("model-a"), eq(JOB), any(), any())).thenReturn("doc-1");

    assertThat(indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)).chunks()).isOne();
    verify(models).embedAll(List.of(chunk.searchableContent()));
  }

  @Test
  void refusesJobsThatAreNotApproved() {
    approvedJob(CHUNKS_REF, null);

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    verify(models, never()).embedAll(anyList());
  }

  @Test
  void rejectsMissingJobsAndIncompleteRequests() {
    assertThatThrownBy(() -> indexer.indexDocument(null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    when(jobs.get(JOB, WORKSPACE)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", null, JOB)))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
  }

  @Test
  void rejectsInvalidChunkArtifactsBeforeEmbedding() {
    approvedJob(CHUNKS_REF, Instant.now());
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(new IndexingChunk(1, "wrong sequence"))));

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class);

    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(new IndexingChunk(0, "text", null, 20L, 10L))));
    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("locations");

    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(new IndexingChunk(0, " "))));
    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class);
    verify(models, never()).embedAll(anyList());
  }

  @Test
  void rejectsArtifactsFromAnotherJobOrWithInvalidLocations() {
    approvedJob(CHUNKS_REF, Instant.now());
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB))
        .thenReturn(new IndexingChunkArtifact(WORKSPACE, UUID.randomUUID(), List.of(new IndexingChunk(0, "a"))));

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class);

    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(new IndexingChunk(0, "a", 0, null, null))));

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("locations");
    verify(models, never()).embedAll(anyList());
  }

  @Test
  void failsWhenTheEmbeddingServiceReturnsTheWrongNumberOfVectors() {
    approvedJob(CHUNKS_REF, Instant.now());
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB)).thenReturn(new IndexingChunkArtifact(
        WORKSPACE, JOB, List.of(new IndexingChunk(0, "a"), new IndexingChunk(1, "b"))));
    when(models.embedAll(anyList())).thenReturn(vectors(1));

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class);
    verify(store, never()).saveChunks(any(), any(), anyList(), anyList(), any(), any(), any(), any());
  }

  @Test
  void failsWhenTheEmbeddingModelChangesBetweenBatches() {
    approvedJob(CHUNKS_REF, Instant.now());
    List<IndexingChunk> chunks = IntStream.range(0, 101).mapToObj(i -> new IndexingChunk(i, "chunk " + i)).toList();
    when(objects.readApprovedChunks(CHUNKS_REF, WORKSPACE, JOB))
        .thenReturn(new IndexingChunkArtifact(WORKSPACE, JOB, chunks));
    when(models.modelId()).thenReturn("model-a", "model-b");
    when(models.embedAll(anyList())).thenReturn(vectors(100)).thenReturn(vectors(1));

    assertThatThrownBy(() -> indexer.indexDocument(new IndexDocumentRequest("a.pdf", WORKSPACE, JOB)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("model changed");
    verify(store, never()).saveChunks(any(), any(), anyList(), anyList(), any(), any(), any(), any());
  }

  @Test
  void reembedsStaleChunksWithTheCurrentModel() {
    when(models.modelId()).thenReturn("model-b");
    when(store.findChunksWithStaleEmbeddings(eq(WORKSPACE), eq("model-b"), anyInt()))
        .thenReturn(List.of(new IndexedChunkStore.ChunkToEmbed(7, "old"), new IndexedChunkStore.ChunkToEmbed(8, "x")))
        .thenReturn(List.of());
    when(models.embedAll(List.of("old", "x"))).thenReturn(vectors(2));

    var result = indexer.reindexMissingEmbeddings(new ReindexRequest(WORKSPACE));

    assertThat(result.chunksEmbedded()).isEqualTo(2);
    verify(store).updateEmbeddings(eq(WORKSPACE), anyList(), eq("model-b"));
  }

  private void approvedJob(String chunksRef, Instant reviewedAt) {
    when(jobs.get(JOB, WORKSPACE)).thenReturn(Optional.of(new IndexingJob(
        JOB, "a.pdf", "key", null, "PROCESSING", Stage.CHUNKING, 0, null, "INDEX", WORKSPACE, null, null,
        "alice", "bob", reviewedAt, null, null, "alice", Instant.now(), null, 1, null, "content", chunksRef)));
  }

  private static List<float[]> vectors(int count) {
    return IntStream.range(0, count).mapToObj(i -> new float[] {i, 1}).toList();
  }
}
