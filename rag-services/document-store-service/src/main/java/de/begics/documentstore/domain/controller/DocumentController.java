package de.begics.documentstore.domain.controller;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.model.DocumentStatus;
import de.begics.documentstore.domain.service.DocumentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentService documentService;
    private final WorkspaceAccessService workspaceAccessService;

    public DocumentController(DocumentService documentService, WorkspaceAccessService workspaceAccessService) {
        this.documentService = documentService;
        this.workspaceAccessService = workspaceAccessService;
    }

    @GetMapping
    public ResponseEntity<List<Document>> getDocumentsInWorkspace(
            Authentication authentication,
            @RequestHeader(name = "X-Workspace-ID", required = false) String workspaceIdHeader) {
        UUID workspaceId = workspaceAccessService.resolve(authentication, workspaceIdHeader);
        List<Document> documents = documentService.getDocumentsInWorkspace(workspaceId);
        return ResponseEntity.ok(documents);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Document> getDocument(
            Authentication authentication,
            @PathVariable UUID id,
            @RequestHeader(name = "X-Workspace-ID", required = false) String workspaceIdHeader) {
        UUID workspaceId = workspaceAccessService.resolve(authentication, workspaceIdHeader);
        Document document = documentService.getDocumentByIdAndWorkspace(id, workspaceId);
        return ResponseEntity.ok(document);
    }

    @PostMapping
    public ResponseEntity<Document> createDocument(
            Authentication authentication,
            @RequestHeader(name = "X-Workspace-ID", required = false) String workspaceIdHeader,
            @RequestBody CreateDocumentRequest request) {
        UUID workspaceId = workspaceAccessService.resolve(authentication, workspaceIdHeader);
        String createdBy = authentication.getName();
        Document document = documentService.createDocument(workspaceId, request.title(), request.source(), createdBy);
        return ResponseEntity.status(HttpStatus.CREATED).body(document);
    }

    @PutMapping("/{id}/status")
    public ResponseEntity<Document> updateDocumentStatus(
            Authentication authentication,
            @PathVariable UUID id,
            @RequestHeader(name = "X-Workspace-ID", required = false) String workspaceIdHeader,
            @RequestBody UpdateDocumentStatusRequest request) {
        UUID workspaceId = workspaceAccessService.resolve(authentication, workspaceIdHeader);
        Document document = documentService.updateDocumentStatus(id, workspaceId, DocumentStatus.valueOf(request.status()));
        return ResponseEntity.ok(document);
    }

    @PutMapping("/{id}/title")
    public ResponseEntity<Document> updateDocumentTitle(
            Authentication authentication,
            @PathVariable UUID id,
            @RequestHeader(name = "X-Workspace-ID", required = false) String workspaceIdHeader,
            @RequestBody UpdateDocumentTitleRequest request) {
        UUID workspaceId = workspaceAccessService.resolve(authentication, workspaceIdHeader);
        Document document = documentService.updateDocumentTitle(id, workspaceId, request.title());
        return ResponseEntity.ok(document);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteDocument(
            Authentication authentication,
            @PathVariable UUID id,
            @RequestHeader(name = "X-Workspace-ID", required = false) String workspaceIdHeader) {
        UUID workspaceId = workspaceAccessService.resolve(authentication, workspaceIdHeader);
        documentService.deleteDocument(id, workspaceId);
        return ResponseEntity.noContent().build();
    }

    public record CreateDocumentRequest(String title, String source) {}
    public record UpdateDocumentStatusRequest(String status) {}
    public record UpdateDocumentTitleRequest(String title) {}

}
