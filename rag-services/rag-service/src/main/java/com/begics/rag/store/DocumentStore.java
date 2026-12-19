package com.begics.rag.store;

import java.util.List;
import java.util.UUID;

/**
 * Read and delete access to the indexed knowledge base. Writes belong to Data Preparation
 * ({@link IndexedChunkStore}).
 */
public interface DocumentStore extends ChunkSearch {
  java.util.Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber);
  List<IndexedDocument> listDocuments(UUID workspaceId);
  long indexedUsage(String ownerSubject);
  /**
   * Lists up to {@code limit} documents that have at least one chunk, newest first, without computing
   * stored byte sizes; {@link IndexedDocument#indexedBytes()} is always 0.
   */
  List<IndexedDocument> listIndexedDocumentsForPlanning(UUID workspaceId, int limit);
  void deleteBySource(UUID workspaceId, String source);
  record IndexedDocument(String id, String source, int chunks, long indexedBytes) {}
  record SourceChunk(String source, String content) {}
  /**
   * Narrows a search. {@code source} (one exact key or filename) and {@code sources} (up to ten, from @mentions) are
   * combined: a passage must come from one of the named documents.
   */
  record DocumentFilter(String source, String documentType, List<String> sources) {
    public DocumentFilter {
      sources = sources == null ? List.of()
          : sources.stream().filter(value -> value != null && !value.isBlank()).map(String::strip).distinct().toList();
    }

    public DocumentFilter(String source, String documentType) {
      this(source, documentType, List.of());
    }
  }
}
