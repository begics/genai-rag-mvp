package com.begics.rag.document;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class RagDocumentAccessService implements FileWorkflowDocumentAccess {
  private final DocumentStore documents;

  public RagDocumentAccessService(DocumentStore documents) {
    this.documents = documents;
  }

  @Override
  public List<IndexedDocument> listDocuments(UUID workspaceId) {
    return documents.listDocuments(workspaceId).stream()
        .map(document -> new IndexedDocument(
            document.id(), document.source(), document.chunks(), document.indexedBytes(), document.replacedBy()))
        .toList();
  }

  @Override
  public Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber) {
    return documents.sourceChunk(workspaceId, documentId, chunkNumber)
        .map(chunk -> new SourceChunk(chunk.source(), chunk.content()));
  }

  @Override
  public void deleteBySource(UUID workspaceId, String source) {
    documents.deleteBySource(workspaceId, source);
  }

  @Override
  public void markReplaced(UUID workspaceId, UUID documentId, UUID replacementId) {
    documents.markReplaced(workspaceId, documentId, replacementId);
  }

  @Override
  public long indexedUsage(String ownerSubject) {
    return documents.indexedUsage(ownerSubject);
  }
}
