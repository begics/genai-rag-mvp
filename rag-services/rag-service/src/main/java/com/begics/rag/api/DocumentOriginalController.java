package com.begics.rag.api;

import com.begics.rag.document.DocumentOriginalService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Serves the original of an indexed PDF to members of its workspace, for opening a cited page. */
@RestController
public class DocumentOriginalController {
  private final DocumentOriginalService originals;
  private final WorkspaceAccessService workspaces;

  public DocumentOriginalController(DocumentOriginalService originals, WorkspaceAccessService workspaces) {
    this.originals = originals;
    this.workspaces = workspaces;
  }

  @GetMapping("/api/documents/{id}/original")
  public ResponseEntity<InputStreamResource> original(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace, @PathVariable UUID id) {
    DocumentOriginalService.OriginalPdf pdf = originals.openPdf(workspaces.resolve(authentication, workspace), id);
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_PDF);
    headers.setContentDisposition(ContentDisposition.inline().filename(pdf.filename(),
        java.nio.charset.StandardCharsets.UTF_8).build());
    headers.setCacheControl(CacheControl.noStore().cachePrivate());
    // The file comes from a user: never sniff it as something else, and give it no scripts or origin of its own.
    headers.set("X-Content-Type-Options", "nosniff");
    headers.set("Content-Security-Policy", "sandbox");
    if (pdf.length() >= 0) {
      headers.setContentLength(pdf.length());
    }
    return ResponseEntity.ok().headers(headers).body(new InputStreamResource(pdf.content()));
  }
}
