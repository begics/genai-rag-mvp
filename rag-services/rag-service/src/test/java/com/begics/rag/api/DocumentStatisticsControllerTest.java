package com.begics.rag.api;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.document.DocumentStatisticsService;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.store.DocumentStatisticsStore;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DocumentStatisticsControllerTest {
  @Test
  void resolvesTheWorkspaceAndReturnsOnlyItsDocumentStatistics() throws Exception {
    UUID workspace = UUID.randomUUID();
    UUID document = UUID.randomUUID();
    var workspaces = Mockito.mock(WorkspaceAccessService.class);
    var store = Mockito.mock(DocumentStatisticsStore.class);
    when(workspaces.resolve(Mockito.any(), Mockito.eq(workspace.toString()))).thenReturn(workspace);
    when(store.find(workspace, document)).thenReturn(
        Optional.of(new DocumentStatisticsStore.Statistics(10L, 7L, 2L, 4, 0, 1, 3)));
    var mvc = MockMvcBuilders.standaloneSetup(
        new DocumentStatisticsController(new DocumentStatisticsService(store), workspaces)).build();

    mvc.perform(get("/api/documents/{id}/statistics", document)
            .principal(new org.springframework.security.authentication.TestingAuthenticationToken("alice", ""))
            .header("X-Workspace-ID", workspace.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.characters").value(10))
        .andExpect(jsonPath("$.letters").value(7))
        .andExpect(jsonPath("$.words").value(2))
        .andExpect(jsonPath("$.physicalPages").value(4))
        .andExpect(jsonPath("$.detectedPictures").value(0))
        .andExpect(jsonPath("$.detectedTables").value(1))
        .andExpect(jsonPath("$.slideCount").value(3))
        .andExpect(jsonPath("$.available").value(true));
    verify(store).find(workspace, document);
  }

  @Test
  void returnsNotFoundForADocumentOutsideTheResolvedWorkspace() throws Exception {
    UUID workspace = UUID.randomUUID();
    UUID document = UUID.randomUUID();
    var workspaces = Mockito.mock(WorkspaceAccessService.class);
    var store = Mockito.mock(DocumentStatisticsStore.class);
    when(workspaces.resolve(Mockito.any(), Mockito.eq(workspace.toString()))).thenReturn(workspace);
    when(store.find(workspace, document)).thenReturn(Optional.empty());
    var mvc = MockMvcBuilders.standaloneSetup(
        new DocumentStatisticsController(new DocumentStatisticsService(store), workspaces)).build();

    mvc.perform(get("/api/documents/{id}/statistics", document)
            .principal(new org.springframework.security.authentication.TestingAuthenticationToken("alice", ""))
            .header("X-Workspace-ID", workspace.toString()))
        .andExpect(status().isNotFound());
  }
}
