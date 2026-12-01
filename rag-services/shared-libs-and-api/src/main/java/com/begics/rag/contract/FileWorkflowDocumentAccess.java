package com.begics.rag.contract;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FileWorkflowDocumentAccess {
  record IndexedDocument(String id, String source, int chunks, long indexedBytes) {}

  record SourceChunk(String source, String content) {}

  List<IndexedDocument> listDocuments(UUID workspaceId);

  Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber);

  void deleteBySource(UUID workspaceId, String source);

  long indexedUsage(String ownerSubject);
}
