package com.begics.rag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels.IndexedDocumentResponse;
import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RagDocumentAccessServiceTest {
  private final DocumentStore store = mock(DocumentStore.class);
  private final RagDocumentAccessService access = new RagDocumentAccessService(store);
  private final UUID workspaceId = UUID.randomUUID();

  @Test
  void mapsIndexedDocumentsForTheFileWorkflowAndTheDocumentList() {
    when(store.listDocuments(workspaceId)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("doc-1", "uploads/a.txt", 3, 1_200)));

    assertThat(access.listDocuments(workspaceId)).containsExactly(
        new FileWorkflowDocumentAccess.IndexedDocument("doc-1", "uploads/a.txt", 3, 1_200));
    assertThat(new IndexedDocumentService(access).list(workspaceId)).containsExactly(
        new IndexedDocumentResponse("doc-1", "uploads/a.txt", 3));
  }

  @Test
  void readsSourceChunksOnlyThroughTheWorkspaceScopedStore() {
    UUID documentId = UUID.randomUUID();
    when(store.sourceChunk(workspaceId, documentId, 2))
        .thenReturn(Optional.of(new DocumentStore.SourceChunk("uploads/a.txt", "chunk text")));

    assertThat(access.sourceChunk(workspaceId, documentId, 2))
        .contains(new FileWorkflowDocumentAccess.SourceChunk("uploads/a.txt", "chunk text"));
    assertThat(access.sourceChunk(workspaceId, documentId, 3)).isEmpty();
  }

  @Test
  void delegatesDeletionAndUsageToTheStore() {
    when(store.indexedUsage("owner")).thenReturn(42L);

    access.deleteBySource(workspaceId, "uploads/a.txt");

    verify(store).deleteBySource(workspaceId, "uploads/a.txt");
    assertThat(access.indexedUsage("owner")).isEqualTo(42L);
  }
}
