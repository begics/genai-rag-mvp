package de.begics.documentstore.domain.service;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.model.DocumentStatus;
import de.begics.documentstore.domain.repository.DocumentStore;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class DocumentService {

    private final DocumentStore documentStore;
    private final WorkspaceAccessService workspaceAccessService;

    public DocumentService(DocumentStore documentStore, WorkspaceAccessService workspaceAccessService) {
        this.documentStore = documentStore;
        this.workspaceAccessService = workspaceAccessService;
    }

    public Document getDocumentByIdAndWorkspace(UUID documentId, UUID workspaceId) {
        return documentStore.findByIdAndWorkspaceId(documentId, workspaceId)
            .orElseThrow(() -> new IllegalArgumentException("Document not found: " + documentId));
    }

    public List<Document> getDocumentsInWorkspace(UUID workspaceId) {
        return documentStore.findByWorkspaceId(workspaceId);
    }

    public Document createDocument(UUID workspaceId, String title, String source, String createdBy) {
        Document document = new Document(
            UUID.randomUUID(),
            workspaceId,
            title,
            source,
            DocumentStatus.PENDING,
            OffsetDateTime.now(),
            OffsetDateTime.now(),
            createdBy
        );
        return documentStore.create(document);
    }

    public Document updateDocumentStatus(UUID documentId, UUID workspaceId, DocumentStatus status) {
        Document document = documentStore.findByIdAndWorkspaceId(documentId, workspaceId)
            .orElseThrow(() -> new IllegalArgumentException("Document not found: " + documentId));
        Document updated = document.withStatus(status);
        return documentStore.update(updated);
    }

    public Document updateDocumentTitle(UUID documentId, UUID workspaceId, String title) {
        Document document = documentStore.findByIdAndWorkspaceId(documentId, workspaceId)
            .orElseThrow(() -> new IllegalArgumentException("Document not found: " + documentId));
        Document updated = document.withTitle(title);
        return documentStore.update(updated);
    }

    public void deleteDocument(UUID documentId, UUID workspaceId) {
        documentStore.delete(documentId, workspaceId);
    }

}
