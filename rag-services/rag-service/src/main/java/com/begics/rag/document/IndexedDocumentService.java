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
        .map(document -> new IndexedDocumentResponse(document.id(), document.source(), document.chunks()))
        .toList();
  }
}
