package de.begics.documentstore.domain.controller;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.service.DocumentService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read/delete access to documents. Documents and chunks are created by the rag-service
 * indexing pipeline, which also owns the database schema.
 */
@RestController
@RequestMapping("/api/documents")
public class DocumentController {
    static final String WORKSPACE_HEADER = "X-Workspace-ID";

    private final DocumentService documentService;
    private final WorkspaceAccessService workspaceAccessService;

    public DocumentController(DocumentService documentService, WorkspaceAccessService workspaceAccessService) {
        this.documentService = documentService;
        this.workspaceAccessService = workspaceAccessService;
    }

    @GetMapping
    public List<Document> list(Authentication authentication,
                               @RequestHeader(name = WORKSPACE_HEADER, required = false) String workspaceHeader) {
        return documentService.getDocumentsInWorkspace(workspaceAccessService.resolve(authentication, workspaceHeader));
    }

    @GetMapping("/{id}")
    public Document get(Authentication authentication, @PathVariable UUID id,
                        @RequestHeader(name = WORKSPACE_HEADER, required = false) String workspaceHeader) {
        return documentService.getDocument(id, workspaceAccessService.resolve(authentication, workspaceHeader));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(Authentication authentication, @PathVariable UUID id,
                                       @RequestHeader(name = WORKSPACE_HEADER, required = false) String workspaceHeader) {
        documentService.deleteDocument(id, workspaceAccessService.resolve(authentication, workspaceHeader));
        return ResponseEntity.noContent().build();
    }
}
