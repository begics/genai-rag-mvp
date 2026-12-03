package com.begics.rag.store;

import java.util.List;
import java.util.UUID;

public interface DocumentStore extends ChunkSearch {
  String save(UUID workspaceId, String source, List<String> chunks, List<float[]> embeddings,
      String embeddingModel, UUID documentId);
  java.util.Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber);
  List<IndexedDocument> listDocuments(UUID workspaceId);
  long indexedUsage(String ownerSubject);
  /**
   * Lists up to {@code limit} documents that have at least one chunk, newest first, without computing
   * stored byte sizes; {@link IndexedDocument#indexedBytes()} is always 0.
   */
  List<IndexedDocument> listIndexedDocumentsForPlanning(UUID workspaceId, int limit);
  List<ChunkToEmbed> findChunksWithStaleEmbeddings(UUID workspaceId, String embeddingModel, int limit);
  void updateEmbedding(UUID workspaceId, long chunkId, float[] embedding, String embeddingModel);
  void updateEmbeddings(UUID workspaceId, List<EmbeddingUpdate> updates, String embeddingModel);
  void deleteBySource(UUID workspaceId, String source);
  record EmbeddingUpdate(long chunkId, float[] embedding) {}
  record IndexedDocument(String id, String source, int chunks, long indexedBytes) {}
  record SourceChunk(String source, String content) {}
  record ChunkToEmbed(long id, String content) {}
  record DocumentFilter(String source, String documentType) {}
}
