package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.service.WorkspaceSearchService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class PassageSearchControllerTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final WorkspaceSearchService service = mock(WorkspaceSearchService.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PassageSearchController(service, workspaces))
      .setControllerAdvice(new ApiExceptionHandler()).build();

  @Test
  void returnsThePassagesOfTheResolvedWorkspace() throws Exception {
    when(workspaces.resolve(any(), eq(WORKSPACE.toString()))).thenReturn(WORKSPACE);
    when(service.search(WORKSPACE, "notice period", 10)).thenReturn(List.of(
        new WorkspaceSearchService.Hit("doc-1", "contract.docx", 3, 2, 0.8, "The notice period is three months.")));

    mvc.perform(post("/api/search").header("X-Workspace-ID", WORKSPACE.toString())
            .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"  notice period \"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.results[0].documentId").value("doc-1"))
        .andExpect(jsonPath("$.results[0].source").value("contract.docx"))
        .andExpect(jsonPath("$.results[0].passage").value(3))
        .andExpect(jsonPath("$.results[0].page").value(2))
        .andExpect(jsonPath("$.results[0].text").value("The notice period is three months."));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"query\":\"  \"}"})
  void needsSearchWords(String body) throws Exception {
    mvc.perform(post("/api/search").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  void refusesAWorkspaceTheCallerIsNotAMemberOf() throws Exception {
    when(workspaces.resolve(any(), any())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));

    mvc.perform(post("/api/search").header("X-Workspace-ID", WORKSPACE.toString())
            .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"notice\"}"))
        .andExpect(status().isForbidden());
    verifyNoInteractions(service);
  }
}
