package com.begics.rag.document;

import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.storage.StoredObjectReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Opens the stored original of an indexed PDF, so a reader can check a cited page. Only PDFs uploaded to the
 * caller's workspace are served; everything else is reported as not found.
 */
@Service
public class DocumentOriginalService {
  private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);

  private final FileWorkflowDocumentAccess documents;
  private final StoredObjectReader objects;

  public DocumentOriginalService(FileWorkflowDocumentAccess documents, StoredObjectReader objects) {
    this.documents = documents;
    this.objects = objects;
  }

  public OriginalPdf openPdf(UUID workspaceId, UUID documentId) {
    String source = documents.sourceChunk(workspaceId, documentId, 0)
        .map(FileWorkflowDocumentAccess.SourceChunk::source)
        .orElseThrow(DocumentOriginalService::notFound);
    WorkspaceAccessService.requireObjectKey(source, workspaceId);
    if (!source.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Only PDF originals can be opened");
    }
    StoredObjectReader.StoredObject object = objects.open(source).orElseThrow(DocumentOriginalService::notFound);
    InputStream content = startingWithPdfSignature(object.content());
    String filename = source.substring(source.lastIndexOf('/') + 1);
    return new OriginalPdf(filename, object.length(), content);
  }

  private static InputStream startingWithPdfSignature(InputStream content) {
    PushbackInputStream stream = new PushbackInputStream(content, PDF_SIGNATURE.length);
    try {
      byte[] start = stream.readNBytes(PDF_SIGNATURE.length);
      if (!Arrays.equals(start, PDF_SIGNATURE)) {
        stream.close();
        throw notFound();
      }
      stream.unread(start);
      return stream;
    } catch (IOException exception) {
      throw new UncheckedIOException("Could not read the stored original", exception);
    }
  }

  private static ResponseStatusException notFound() {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, "Original document not found");
  }

  /** {@code length} is -1 when storage did not report it. The caller closes {@code content}. */
  public record OriginalPdf(String filename, long length, InputStream content) {}
}
