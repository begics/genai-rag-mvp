package de.begics.documentstore.domain.service;

import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.repository.DocumentStore;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DocumentService {

    private final DocumentStore documentStore;

    public DocumentService(DocumentStore documentStore) {
        this.documentStore = documentStore;
    }

    public List<Document> getDocumentsInWorkspace(UUID workspaceId) {
        return documentStore.findByWorkspaceId(workspaceId);
    }

    public Document getDocument(UUID documentId, UUID workspaceId) {
        return documentStore.findByIdAndWorkspaceId(documentId, workspaceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
    }

    public void deleteDocument(UUID documentId, UUID workspaceId) {
        if (!documentStore.delete(documentId, workspaceId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found");
        }
    }
}
