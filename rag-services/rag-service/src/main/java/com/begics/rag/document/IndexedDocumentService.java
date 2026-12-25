package com.begics.rag.document;

import com.begics.rag.contract.ApiModels.IndexedDocumentResponse;
import com.begics.rag.contract.FileWorkflowDocumentAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class IndexedDocumentService {
  private final FileWorkflowDocumentAccess documents;

  public IndexedDocumentService(FileWorkflowDocumentAccess documents) {
    this.documents = documents;
  }

  public List<IndexedDocumentResponse> list(UUID workspaceId) {
    return documents.listDocuments(workspaceId).stream()
        .map(document -> new IndexedDocumentResponse(document.id(), document.source(), document.chunks(),
            document.replacedBy()))
        .toList();
  }

  /**
   * Marks {@code documentId} as replaced by {@code replacementId} (or current again when null) and returns the
   * document as listed afterwards.
   */
  public IndexedDocumentResponse markReplaced(UUID workspaceId, UUID documentId, UUID replacementId) {
    try {
      documents.markReplaced(workspaceId, documentId, replacementId);
    } catch (java.util.NoSuchElementException missing) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.NOT_FOUND, missing.getMessage());
    } catch (IllegalArgumentException invalid) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT, invalid.getMessage());
    }
    return list(workspaceId).stream().filter(document -> document.id().equals(documentId.toString())).findFirst()
        .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.NOT_FOUND, "The document was not found"));
  }
}
