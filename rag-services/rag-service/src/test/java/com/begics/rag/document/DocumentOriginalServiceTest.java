package com.begics.rag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.contract.FileWorkflowDocumentAccess.SourceChunk;
import com.begics.rag.storage.StoredObjectReader;
import com.begics.rag.storage.StoredObjectReader.StoredObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class DocumentOriginalServiceTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final UUID DOCUMENT = UUID.randomUUID();
  private final FileWorkflowDocumentAccess documents = mock(FileWorkflowDocumentAccess.class);
  private final StoredObjectReader objects = mock(StoredObjectReader.class);
  private final DocumentOriginalService service = new DocumentOriginalService(documents, objects);

  private void indexed(String source) {
    when(documents.sourceChunk(WORKSPACE, DOCUMENT, 0)).thenReturn(Optional.of(new SourceChunk(source, "text")));
  }

  @Test
  void opensTheStoredPdfOfADocumentInTheWorkspace() throws IOException {
    String key = "uploads/" + WORKSPACE + "/abc/report.pdf";
    indexed(key);
    byte[] pdf = "%PDF-1.7 pages".getBytes(StandardCharsets.US_ASCII);
    when(objects.open(key)).thenReturn(Optional.of(new StoredObject(pdf.length, new ByteArrayInputStream(pdf))));

    DocumentOriginalService.OriginalPdf original = service.openPdf(WORKSPACE, DOCUMENT);

    assertThat(original.filename()).isEqualTo("report.pdf");
    assertThat(original.length()).isEqualTo(pdf.length);
    assertThat(original.content().readAllBytes()).isEqualTo(pdf);
  }

  @Test
  void anUnknownDocumentOrAnotherWorkspacesKeyIsNotFound() {
    assertNotFound();
    indexed("uploads/" + UUID.randomUUID() + "/abc/report.pdf");
    assertNotFound();
    verify(objects, never()).open(any());
  }

  @Test
  void onlyPdfsAreServed() {
    indexed("uploads/" + WORKSPACE + "/abc/page.html");

    assertNotFound();
    verify(objects, never()).open(any());
  }

  @Test
  void aMissingObjectOrOneThatIsNotReallyAPdfIsNotFound() {
    String key = "uploads/" + WORKSPACE + "/abc/report.pdf";
    indexed(key);
    when(objects.open(key)).thenReturn(Optional.empty());
    assertNotFound();

    byte[] html = "<html><script>".getBytes(StandardCharsets.US_ASCII);
    when(objects.open(key)).thenReturn(Optional.of(new StoredObject(html.length, new ByteArrayInputStream(html))));
    assertNotFound();
  }

  private void assertNotFound() {
    assertThatThrownBy(() -> service.openPdf(WORKSPACE, DOCUMENT))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
  }
}
