package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexedChunkStore;
import com.begics.rag.store.IndexingJobStore;
import io.opentelemetry.api.OpenTelemetry;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Data-preparation stage: embeds the approved chunks of an indexing job and stores them in the
 * vector knowledge base. Embeddings come from the same EmbeddingModel bean used for retrieval, so the model
 * used for indexing always matches the query embeddings.
 */
@Component
public class LocalDocumentIndexer implements IndexingTarget {
  static final int MAX_DOCUMENT_CHUNKS = 10_000;
  static final int MAX_TOTAL_CHUNK_CHARACTERS = 10_000_000;
  static final int MAX_EMBED_BATCH_SIZE = 100;

  private final IndexingJobStore jobs;
  private final S3ObjectWriter objects;
  private final EmbeddingModel models;
  private final IndexedChunkStore store;
  private final TraceOperations tracing;

  @Autowired
  public LocalDocumentIndexer(IndexingJobStore jobs, S3ObjectWriter objects, EmbeddingModel models,
      IndexedChunkStore store, OpenTelemetry openTelemetry) {
    this(jobs, objects, models, store, new TraceOperations(openTelemetry));
  }

  LocalDocumentIndexer(IndexingJobStore jobs, S3ObjectWriter objects, EmbeddingModel models,
      IndexedChunkStore store, TraceOperations tracing) {
    this.jobs = jobs;
    this.objects = objects;
    this.models = models;
    this.store = store;
    this.tracing = tracing;
  }

  @Override
  public IndexingResult indexDocument(IndexDocumentRequest request) {
    if (request == null || request.workspaceId() == null || request.indexingJobId() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indexing request must identify its workspace and job");
    }
    var job = jobs.get(request.indexingJobId(), request.workspaceId())
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    if (!"PROCESSING".equals(job.status()) || job.reviewedAt() == null
        || job.chunksRef() == null || job.chunksRef().isBlank()) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Approved chunks are not available for this job");
    }
    IndexingChunkArtifact artifact =
        objects.readApprovedChunks(job.chunksRef(), request.workspaceId(), request.indexingJobId());
    List<String> chunks = validatedContents(artifact, request);
    return tracing.span("indexing.index_document", span -> {
      var claim = new IndexingJobStore.Claim(job.id(), job.attemptCount());
      Embedded embedded = embedInBatches(chunks, claim);
      // The atomic stage transition prevents cancellation from racing a committed index save.
      jobs.updateStage(claim, IndexingJobStore.Stage.SAVING);
      String documentId = tracing.span("indexing.persist", ignored ->
          store.saveChunks(request.workspaceId(), request.source(), artifact.chunks().stream()
                  .map(chunk -> new IndexedChunkStore.StoredChunk(
                      chunk.content(), chunk.searchContent(), chunk.pageNumber())).toList(),
              embedded.vectors(), embedded.modelId(),
              request.indexingJobId(), artifact.textStatistics(), artifact.layout()));
      span.setAttribute("indexing.chunk_count", chunks.size());
      return new IndexingResult(documentId, chunks.size());
    });
  }

  @Override
  public ReindexResult reindexMissingEmbeddings(ReindexRequest request) {
    if (request == null || request.workspaceId() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Re-index request must identify its workspace");
    }
    return tracing.span("indexing.reembed", span -> {
      String modelId = models.modelId();
      int total = 0;
      List<IndexedChunkStore.ChunkToEmbed> batch;
      while (!(batch = store.findChunksWithStaleEmbeddings(
          request.workspaceId(), modelId, MAX_EMBED_BATCH_SIZE)).isEmpty()) {
        List<float[]> vectors = embedBatch(batch.stream().map(IndexedChunkStore.ChunkToEmbed::content).toList(),
            modelId);
        List<IndexedChunkStore.EmbeddingUpdate> updates = new ArrayList<>(batch.size());
        for (int i = 0; i < batch.size(); i++) {
          updates.add(new IndexedChunkStore.EmbeddingUpdate(batch.get(i).id(), vectors.get(i)));
        }
        tracing.span("indexing.persist_embedding", () ->
            store.updateEmbeddings(request.workspaceId(), updates, modelId));
        total += updates.size();
      }
      span.setAttribute("indexing.reembedded_chunk_count", total);
      return new ReindexResult(total);
    });
  }

  private static List<String> validatedContents(IndexingChunkArtifact artifact, IndexDocumentRequest request) {
    if (artifact == null || !request.workspaceId().equals(artifact.workspaceId())
        || !request.indexingJobId().equals(artifact.indexingJobId())
        || artifact.chunks() == null || artifact.chunks().isEmpty()
        || artifact.chunks().size() > MAX_DOCUMENT_CHUNKS) {
      throw new IllegalStateException("Approved chunk artifact is invalid");
    }
    int totalCharacters = 0;
    for (int i = 0; i < artifact.chunks().size(); i++) {
      IndexingChunk chunk = artifact.chunks().get(i);
      if (chunk == null || chunk.sequence() != i || chunk.content() == null || chunk.content().isBlank()) {
        throw new IllegalStateException("Approved chunk artifact is invalid");
      }
      if (chunk.pageNumber() != null && chunk.pageNumber() < 1
          || chunk.startTimeMillis() != null && chunk.startTimeMillis() < 0
          || chunk.endTimeMillis() != null && chunk.endTimeMillis() < 0
          || chunk.startTimeMillis() != null && chunk.endTimeMillis() != null
              && chunk.endTimeMillis() < chunk.startTimeMillis()) {
        throw new IllegalStateException("Approved chunk artifact has invalid locations");
      }
      totalCharacters = Math.addExact(totalCharacters, chunk.content().length());
      if (totalCharacters > MAX_TOTAL_CHUNK_CHARACTERS) {
        throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Approved chunks exceed the size limit");
      }
    }
    return artifact.chunks().stream().map(IndexingChunk::searchableContent).toList();
  }

  private Embedded embedInBatches(List<String> chunks, IndexingJobStore.Claim claim) {
    List<float[]> vectors = new ArrayList<>(chunks.size());
    String modelId = null;
    int batchSize = MAX_EMBED_BATCH_SIZE;
    for (int start = 0; start < chunks.size(); start += batchSize) {
      jobs.updateProgress(claim, IndexingJobStore.Stage.EMBEDDING, start, chunks.size());
      List<String> batch = chunks.subList(start, Math.min(start + batchSize, chunks.size()));
      EmbedResponse response = embed(batch);
      if (modelId == null) {
        modelId = response.modelId();
      } else if (!modelId.equals(response.modelId())) {
        throw new IllegalStateException("Embedding model changed while indexing a document");
      }
      vectors.addAll(response.vectors());
    }
    return new Embedded(modelId, vectors);
  }

  private List<float[]> embedBatch(List<String> texts, String expectedModelId) {
    EmbedResponse response = embed(texts);
    if (!expectedModelId.equals(response.modelId())) {
      throw new IllegalStateException("Embedding model changed while re-indexing");
    }
    return response.vectors();
  }

  private EmbedResponse embed(List<String> texts) {
    EmbedResponse response = tracing.span("indexing.embedding", span -> {
      span.setAttribute("indexing.embedding.input_count", texts.size());
      return new EmbedResponse(models.modelId(), models.embedAll(List.copyOf(texts)));
    });
    if (response == null || response.modelId() == null || response.modelId().isBlank()
        || response.vectors() == null || response.vectors().size() != texts.size()) {
      throw new IllegalStateException("Embedding service returned a different number of vectors than inputs");
    }
    return response;
  }

  private record Embedded(String modelId, List<float[]> vectors) {}

  private record EmbedResponse(String modelId, List<float[]> vectors) {}
}
