package de.begics.documentstore.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.repository.DocumentStore;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class DocumentServiceTest {
    private final DocumentStore store = mock(DocumentStore.class);
    private final DocumentService service = new DocumentService(store);
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID documentId = UUID.randomUUID();

    @Test
    void returnsDocumentFromTheWorkspace() {
        Document document = new Document(documentId, workspaceId, "a.pdf", "pdf", OffsetDateTime.now());
        when(store.findByIdAndWorkspaceId(documentId, workspaceId)).thenReturn(Optional.of(document));

        assertThat(service.getDocument(documentId, workspaceId)).isEqualTo(document);
    }

    @Test
    void reportsMissingDocumentsAsNotFound() {
        when(store.findByIdAndWorkspaceId(documentId, workspaceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getDocument(documentId, workspaceId))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void reportsDeletingAMissingDocumentAsNotFound() {
        when(store.delete(documentId, workspaceId)).thenReturn(false);

        assertThatThrownBy(() -> service.deleteDocument(documentId, workspaceId))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
