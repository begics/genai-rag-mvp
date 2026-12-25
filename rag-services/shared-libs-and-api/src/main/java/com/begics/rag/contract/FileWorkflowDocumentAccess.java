package com.begics.rag.contract;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FileWorkflowDocumentAccess {
  /** {@code replacedBy} is the id of the newer version this document was marked as replaced by, or null. */
  record IndexedDocument(String id, String source, int chunks, long indexedBytes, String replacedBy) {
    public IndexedDocument(String id, String source, int chunks, long indexedBytes) {
      this(id, source, chunks, indexedBytes, null);
    }
  }

  record SourceChunk(String source, String content) {}

  List<IndexedDocument> listDocuments(UUID workspaceId);

  Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber);

  void deleteBySource(UUID workspaceId, String source);

  long indexedUsage(String ownerSubject);

  /** Marks a document as replaced by a newer version of the same workspace, or clears the mark (null). */
  default void markReplaced(UUID workspaceId, UUID documentId, UUID replacementId) {
    throw new UnsupportedOperationException("Replaced versions are not supported here");
  }
}
