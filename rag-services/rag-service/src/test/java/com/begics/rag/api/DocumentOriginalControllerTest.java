package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.document.DocumentOriginalService;
import com.begics.rag.service.WorkspaceAccessService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class DocumentOriginalControllerTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final DocumentOriginalService originals = mock(DocumentOriginalService.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new DocumentOriginalController(originals, workspaces))
      .setControllerAdvice(new ApiExceptionHandler()).build();

  @Test
  void servesThePdfInlineWithoutCachingSniffingOrScripts() throws Exception {
    UUID document = UUID.randomUUID();
    byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(originals.openPdf(WORKSPACE, document)).thenReturn(
        new DocumentOriginalService.OriginalPdf("Bericht Zürich.pdf", pdf.length, new ByteArrayInputStream(pdf)));

    mvc.perform(get("/api/documents/{id}/original", document).principal(new TestingAuthenticationToken("u", "n/a"))
            .header("X-Workspace-ID", WORKSPACE.toString()))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Type", "application/pdf"))
        .andExpect(header().string("Content-Disposition",
            org.hamcrest.Matchers.startsWith("inline; filename=")))
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(header().string("Content-Security-Policy", "sandbox"))
        .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
        .andExpect(header().longValue("Content-Length", pdf.length))
        .andExpect(content().bytes(pdf));
  }

  @Test
  void aDocumentWithoutAPdfOriginalIsNotFound() throws Exception {
    UUID document = UUID.randomUUID();
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(originals.openPdf(WORKSPACE, document))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Original document not found"));

    mvc.perform(get("/api/documents/{id}/original", document).principal(new TestingAuthenticationToken("u", "n/a")))
        .andExpect(status().isNotFound());
  }
}
