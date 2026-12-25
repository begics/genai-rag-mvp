package com.begics.rag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class IndexedDocumentServiceTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final FileWorkflowDocumentAccess access = mock(FileWorkflowDocumentAccess.class);
  private final IndexedDocumentService service = new IndexedDocumentService(access);

  @Test
  void returnsTheDocumentWithItsNewMark() {
    UUID older = UUID.randomUUID();
    UUID newer = UUID.randomUUID();
    when(access.listDocuments(WORKSPACE)).thenReturn(List.of(
        new FileWorkflowDocumentAccess.IndexedDocument(older.toString(), "v3.txt", 2, 10, newer.toString()),
        new FileWorkflowDocumentAccess.IndexedDocument(newer.toString(), "v4.txt", 2, 10)));

    var document = service.markReplaced(WORKSPACE, older, newer);

    assertThat(document.replacedBy()).isEqualTo(newer.toString());
    assertThat(service.list(WORKSPACE)).extracting(d -> d.replacedBy()).containsExactly(newer.toString(), null);
  }

  @Test
  void answersNotFoundAndConflictInsteadOfAnInternalError() {
    UUID older = UUID.randomUUID();
    UUID newer = UUID.randomUUID();
    doThrow(new NoSuchElementException("The newer version was not found"))
        .when(access).markReplaced(WORKSPACE, older, newer);
    assertThatThrownBy(() -> service.markReplaced(WORKSPACE, older, newer))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(404));
    doThrow(new IllegalArgumentException("The newer version is itself replaced"))
        .when(access).markReplaced(WORKSPACE, newer, older);
    assertThatThrownBy(() -> service.markReplaced(WORKSPACE, newer, older))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
    // Marked, but no longer listed (deleted meanwhile).
    UUID gone = UUID.randomUUID();
    when(access.listDocuments(WORKSPACE)).thenReturn(List.of());
    assertThatThrownBy(() -> service.markReplaced(WORKSPACE, gone, null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(404));
  }
}
