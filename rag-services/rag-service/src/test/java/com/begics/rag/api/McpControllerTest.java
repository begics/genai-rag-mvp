package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.WorkspaceSearchService;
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
  private final WorkspaceSearchService searchService = mock(WorkspaceSearchService.class);
  private final QueryCoordinator coordinator = mock(QueryCoordinator.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final com.begics.rag.operating.OperatingModeStore modes =
      mock(com.begics.rag.operating.OperatingModeStore.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new McpController(searchService, coordinator,
      new StaticListableBeanFactory().getBeanProvider(com.begics.rag.catalog.CatalogSearchService.class), workspaces,
      JsonMapper.builder().build(), new StaticListableBeanFactory(java.util.Map.of("modes", modes))
          .getBeanProvider(com.begics.rag.operating.OperatingModeStore.class)))
      .setControllerAdvice(new ApiExceptionHandler()).build();
  private static final org.springframework.security.core.Authentication MEMBER =
      new org.springframework.security.authentication.TestingAuthenticationToken("member", null, "ROLE_USER");
  private static final org.springframework.security.core.Authentication FULL_ACCESS =
      new org.springframework.security.authentication.TestingAuthenticationToken("admin", null, "ROLE_FULL_ACCESS");

  private org.springframework.test.web.servlet.ResultActions rpc(String body) throws Exception {
    return rpc(body, FULL_ACCESS);
  }

  private org.springframework.test.web.servlet.ResultActions rpc(String body,
      org.springframework.security.core.Authentication caller) throws Exception {
    return mvc.perform(post("/api/mcp").principal(caller).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  @Test
  void initializeAndListTheThreeTools() throws Exception {
    when(modes.current()).thenReturn(state(com.begics.rag.operating.OperatingMode.NORMAL));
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
    when(searchService.search(WORKSPACE, "maintenance", 5)).thenReturn(List.of(
        new WorkspaceSearchService.Hit("d1", "handbook.pdf", 3, 3, 0.9, "Starts on Sunday")));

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

  private static com.begics.rag.operating.OperatingModeStore.State state(com.begics.rag.operating.OperatingMode mode) {
    return new com.begics.rag.operating.OperatingModeStore.State(mode, "maintenance", "admin", java.time.Instant.EPOCH);
  }

  /** The web catalog search is for full-access accounts and paused in read-only mode; MCP must not get around that. */
  @Test
  void catalogSearchNeedsFullAccessAndStopsInReadOnlyMode() throws Exception {
    when(modes.current()).thenReturn(state(com.begics.rag.operating.OperatingMode.NORMAL));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", MEMBER)
        .andExpect(jsonPath("$.result.tools[*].name").value(
            org.hamcrest.Matchers.containsInAnyOrder("search_workspace", "ask")));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"catalog_search\","
        + "\"arguments\":{\"topic\":\"x\"}}}", MEMBER)
        .andExpect(jsonPath("$.result.isError").value(true))
        .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.containsString("full access")));

    when(modes.current()).thenReturn(state(com.begics.rag.operating.OperatingMode.READ_ONLY));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"catalog_search\","
        + "\"arguments\":{\"topic\":\"x\"}}}", FULL_ACCESS)
        .andExpect(jsonPath("$.result.isError").value(true))
        .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.containsString("read-only")));
    // Reading the workspace goes on in read-only mode, as on the web.
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(searchService.search(WORKSPACE, "x", 5)).thenReturn(List.of());
    rpc("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"search_workspace\","
        + "\"arguments\":{\"query\":\"x\"}}}", MEMBER)
        .andExpect(jsonPath("$.result.isError").value(false));
  }

  @Test
  void aWorkspaceTheCallerMayNotUseIsRefusedAsAnHttpError() throws Exception {
    when(workspaces.resolve(any(), any())).thenThrow(new ResponseStatusException(
        org.springframework.http.HttpStatus.FORBIDDEN, "Workspace access denied"));
    rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"search_workspace\","
        + "\"arguments\":{\"query\":\"x\"}}}").andExpect(status().isForbidden());
  }

  private static final String SEARCH_CALL = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":"
      + "{\"name\":\"search_workspace\",\"arguments\":{\"query\":\"x\"}}}";

  @Test
  void anExpiredSignInIsRefusedAsAnHttpError() throws Exception {
    when(workspaces.resolve(any(), any())).thenThrow(new ResponseStatusException(
        org.springframework.http.HttpStatus.UNAUTHORIZED, "Sign in again"));
    rpc(SEARCH_CALL).andExpect(status().isUnauthorized());
  }

  /** The agent reads the reason and can try again later; the protocol call itself worked. */
  @Test
  void aBusyProviderIsAToolErrorWithItsReason() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(searchService.search(any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenThrow(
        new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Too busy; try again"));
    rpc(SEARCH_CALL).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(true))
        .andExpect(jsonPath("$.result.content[0].text").value("Too busy; try again"));
  }
}
