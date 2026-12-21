package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class McpControllerTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final Retriever retriever = mock(Retriever.class);
  private final QueryCoordinator coordinator = mock(QueryCoordinator.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new McpController(retriever, coordinator,
      new StaticListableBeanFactory().getBeanProvider(com.begics.rag.catalog.CatalogSearchService.class), workspaces,
      JsonMapper.builder().build())).setControllerAdvice(new ApiExceptionHandler()).build();

  private org.springframework.test.web.servlet.ResultActions rpc(String body) throws Exception {
    return mvc.perform(post("/api/mcp").contentType(MediaType.APPLICATION_JSON).content(body));
  }

  @Test
  void initializeAndListTheThreeTools() throws Exception {
    rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}").andExpect(status().isOk())
        .andExpect(jsonPath("$.result.protocolVersion").value("2025-06-18"))
        .andExpect(jsonPath("$.result.capabilities.tools").exists());
    rpc("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
        .andExpect(jsonPath("$.result.tools[*].name").value(
            org.hamcrest.Matchers.containsInAnyOrder("search_workspace", "ask", "catalog_search")));
    rpc("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").andExpect(status().isAccepted());
    rpc("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"nope\"}").andExpect(jsonPath("$.error.code").value(-32601));
    rpc("{\"id\":4}").andExpect(jsonPath("$.error.code").value(-32600));
  }

  @Test
  void searchWorkspaceReturnsPassagesFromTheCallersWorkspaceOnly() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(retriever.retrieve(any())).thenReturn(new RetrievalResult(List.of(
        new RetrievedChunk("d1", "uploads/w/k/handbook.pdf", 2, "Starts on Sunday", 0.9, 3, "Starts on Sunday", "", "")), 1));

    rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"search_workspace\","
        + "\"arguments\":{\"query\":\"maintenance\"}}}")
        .andExpect(jsonPath("$.result.isError").value(false))
        .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.allOf(
            org.hamcrest.Matchers.containsString("handbook.pdf"), org.hamcrest.Matchers.containsString("\"page\":3"),
            org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("uploads/w")))));
  }

  @Test
  void askReturnsTheGroundedAnswerAndToolFailuresAreToolErrors() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class))).thenReturn(new ApiModels.QueryResponse("Sunday [1].",
        List.of(new ApiModels.SourceReference("d", "uploads/w/k/a.pdf", 0, "Sunday", null))));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"ask\","
        + "\"arguments\":{\"question\":\"When?\"}}}")
        .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.containsString("Sunday [1].")));

    rpc("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"ask\",\"arguments\":{}}}")
        .andExpect(jsonPath("$.result.isError").value(true));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"catalog_search\","
        + "\"arguments\":{\"topic\":\"x\"}}}")
        .andExpect(jsonPath("$.result.isError").value(true))
        .andExpect(jsonPath("$.result.content[0].text").value("Catalog search is not enabled on this server"));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"drop_tables\"}}")
        .andExpect(jsonPath("$.error.code").value(-32602));
  }

  @Test
  void aWorkspaceTheCallerMayNotUseIsRefusedAsAnHttpError() throws Exception {
    when(workspaces.resolve(any(), any())).thenThrow(new ResponseStatusException(
        org.springframework.http.HttpStatus.FORBIDDEN, "Workspace access denied"));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"search_workspace\","
        + "\"arguments\":{\"query\":\"x\"}}}").andExpect(status().isForbidden());
  }
}
