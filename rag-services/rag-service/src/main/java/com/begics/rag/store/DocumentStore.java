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
  /** {@code replacedBy} is the id of the newer version this document was marked as replaced by, or null. */
  record IndexedDocument(String id, String source, int chunks, long indexedBytes, String replacedBy) {
    public IndexedDocument(String id, String source, int chunks, long indexedBytes) {
      this(id, source, chunks, indexedBytes, null);
    }
  }

  /**
   * Marks {@code documentId} as replaced by {@code replacementId}, a current document of the same workspace, or makes
   * it current again when {@code replacementId} is null. Search leaves replaced documents out unless the filter asks
   * for them ({@link DocumentFilter#includeReplaced()}).
   *
   * @throws java.util.NoSuchElementException when either document is not in the workspace
   * @throws IllegalArgumentException when a document would replace itself or the replacement is itself replaced
   */
  default void markReplaced(UUID workspaceId, UUID documentId, UUID replacementId) {
    throw new UnsupportedOperationException("This document store cannot mark replaced versions");
  }
  record SourceChunk(String source, String content) {}
  /**
   * Narrows a search. {@code source} (one exact key or filename) and {@code sources} (up to ten, from @mentions) are
   * combined: a passage must come from one of the named documents. {@code includeReplaced} also searches documents marked
   * as replaced by a newer version.
   */
  record DocumentFilter(String source, String documentType, List<String> sources, boolean includeReplaced) {
    public DocumentFilter {
      sources = sources == null ? List.of()
          : sources.stream().filter(value -> value != null && !value.isBlank()).map(String::strip).distinct().toList();
    }

    public DocumentFilter(String source, String documentType, List<String> sources) {
      this(source, documentType, sources, false);
    }

    public DocumentFilter(String source, String documentType) {
      this(source, documentType, List.of());
    }

    public DocumentFilter withReplaced() {
      return new DocumentFilter(source, documentType, sources, true);
    }
  }
}
