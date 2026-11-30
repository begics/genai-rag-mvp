package com.begics.rag.internal;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.service.RagDocumentAccessService;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.internal-service.enabled", havingValue = "true")
@RequestMapping("/internal/documents")
public class InternalDocumentController {
  private final RagDocumentAccessService documents;

  public InternalDocumentController(RagDocumentAccessService documents) {
    this.documents = documents;
  }

  @GetMapping("/workspaces/{workspaceId}")
  public List<FileWorkflowDocumentAccess.IndexedDocument> listDocuments(@PathVariable UUID workspaceId) {
    return documents.listDocuments(workspaceId);
  }

  @GetMapping("/workspaces/{workspaceId}/{documentId}/chunks/{chunkNumber}")
  public ResponseEntity<FileWorkflowDocumentAccess.SourceChunk> sourceChunk(
      @PathVariable UUID workspaceId, @PathVariable UUID documentId, @PathVariable int chunkNumber) {
    return documents.sourceChunk(workspaceId, documentId, chunkNumber)
        .map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).build());
  }

  @DeleteMapping("/workspaces/{workspaceId}/source")
  public ResponseEntity<Void> deleteBySource(
      @PathVariable UUID workspaceId, @RequestParam String source) {
    documents.deleteBySource(workspaceId, source);
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/owners/{subject}/indexed-usage")
  public long indexedUsage(@PathVariable String subject) {
    return documents.indexedUsage(subject);
  }
}
