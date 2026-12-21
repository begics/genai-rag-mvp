package com.begics.rag.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.ScholarlyImportController;
import com.begics.rag.contract.ApiModels.UploadResponse;
import com.begics.rag.preparation.scholarly.ScholarlyImportService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(controllers = ScholarlyImportController.class)
@Import(SecurityConfiguration.class)
@Tag("security")
class ScholarlyImportSecurityTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final UploadResponse PAPER = new UploadResponse(
      "uploads/w/k/Attention - arXiv-1706.03762.pdf", "Attention - arXiv-1706.03762.pdf", "application/pdf", 2_215_244,
      true);

  @Autowired private MockMvc mvc;
  @MockitoBean private ScholarlyImportService imports;
  @MockitoBean private WorkspaceAccessService workspaces;
  @MockitoBean @Qualifier("apiJwtDecoder") private JwtDecoder apiJwtDecoder;

  private static org.springframework.test.web.servlet.request.RequestPostProcessor fullAccess() {
    return oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_FULL_ACCESS"));
  }

  @Test
  void signedOutAndLimitedUsersCannotImport() throws Exception {
    for (String path : new String[] {"/api/uploads/arxiv", "/api/uploads/doi", "/api/uploads/catalog-text"}) {
      mvc.perform(post(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
          .andExpect(status().isUnauthorized());
      mvc.perform(post(path).with(oidcLogin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
              .content("{\"arxivId\":\"1706.03762\",\"doi\":\"10.1/x\",\"source\":\"GUTENBERG\",\"id\":\"1342\"}"))
          .andExpect(status().isForbidden());
    }
    verifyNoInteractions(imports);
  }

  @Test
  void aNewImportIsCreatedAndARepeatReturnsTheFirstImport() throws Exception {
    when(workspaces.resolve(any(), eq(WORKSPACE.toString()))).thenReturn(WORKSPACE);
    when(imports.importArxiv(eq("1706.03762"), eq(WORKSPACE), any()))
        .thenReturn(new ScholarlyImportService.Result(PAPER, true))
        .thenReturn(new ScholarlyImportService.Result(PAPER, false));

    for (int expected : new int[] {201, 200}) {
      mvc.perform(post("/api/uploads/arxiv").with(fullAccess()).with(csrf())
              .header("X-Workspace-ID", WORKSPACE.toString())
              .contentType(MediaType.APPLICATION_JSON).content("{\"arxivId\":\"1706.03762\"}"))
          .andExpect(status().is(expected))
          .andExpect(jsonPath("$.key").value(PAPER.key()))
          .andExpect(jsonPath("$.contentType").value("application/pdf"))
          .andExpect(jsonPath("$.indexable").value(true));
    }
  }

  @Test
  void catalogTextsAreImportedByCatalogAndIdentifier() throws Exception {
    when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE);
    var book = new com.begics.rag.contract.ApiModels.UploadResponse("uploads/w/k/Pride - gutenberg-1342.txt",
        "Pride - gutenberg-1342.txt", "text/plain", 700_000, true);
    when(imports.importCatalogText(eq("GUTENBERG"), eq("1342"), eq(WORKSPACE), any()))
        .thenReturn(new ScholarlyImportService.Result(book, true));

    mvc.perform(post("/api/uploads/catalog-text").with(fullAccess()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"GUTENBERG\",\"id\":\"1342\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.contentType").value("text/plain"));
    mvc.perform(post("/api/uploads/catalog-text").with(fullAccess()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"GUTENBERG\",\"id\":\" \"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void doiImportsUseTheCallersWorkspace() throws Exception {
    when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE);
    when(imports.importDoi(eq("10.1038/nature12373"), eq(WORKSPACE), any()))
        .thenReturn(new ScholarlyImportService.Result(PAPER, true));

    mvc.perform(post("/api/uploads/doi").with(fullAccess()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"doi\":\"10.1038/nature12373\"}"))
        .andExpect(status().isCreated());
    verify(imports).importDoi(eq("10.1038/nature12373"), eq(WORKSPACE), any());
  }

  @Test
  void aMissingIdentifierIsABadRequestAndServiceRefusalsKeepTheirStatus() throws Exception {
    when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE);
    mvc.perform(post("/api/uploads/arxiv").with(fullAccess()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"arxivId\":\"  \"}"))
        .andExpect(status().isBadRequest());
    mvc.perform(post("/api/uploads/doi").with(fullAccess()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"doi\":\"" + "1".repeat(401) + "\"}"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(imports);

    when(imports.importDoi(any(), any(), any())).thenThrow(new ResponseStatusException(
        HttpStatus.UNPROCESSABLE_CONTENT, "This paper's licence is missing or not on the allowed list"));
    mvc.perform(post("/api/uploads/doi").with(fullAccess()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"doi\":\"10.1/closed\"}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.message").value("This paper's licence is missing or not on the allowed list"));
  }
}
