package com.begics.rag.api;

import com.begics.rag.catalog.CatalogEntry;
import com.begics.rag.catalog.CatalogQuery;
import com.begics.rag.catalog.CatalogSearchService;
import com.begics.rag.catalog.CatalogSource;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.operating.OperatingModeFilter;
import com.begics.rag.operating.OperatingModeStore;
import com.begics.rag.service.AnswerProgress;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.service.WorkspaceSearchService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A Model Context Protocol server (streamable HTTP, JSON-RPC 2.0, one JSON answer per request) so other AI agents
 * can use a workspace. It sits behind the same authentication and workspace check as the rest of the API and offers
 * three tools: {@code search_workspace}, {@code ask} and {@code catalog_search}. Tool failures are tool results
 * with {@code isError}, as the protocol asks; protocol errors use JSON-RPC error codes.
 */
@RestController
@RequestMapping("/api/mcp")
public class McpController {
  static final String PROTOCOL = "2025-06-18";
  private static final int MAX_RESULTS = 10;

  private final WorkspaceSearchService search;
  private final QueryCoordinator coordinator;
  private final ObjectProvider<CatalogSearchService> catalog;
  private final WorkspaceAccessService workspaces;
  private final ObjectMapper json;
  private final ObjectProvider<OperatingModeStore> modes;

  public McpController(WorkspaceSearchService search, QueryCoordinator coordinator, ObjectProvider<CatalogSearchService> catalog,
      WorkspaceAccessService workspaces, ObjectMapper json, ObjectProvider<OperatingModeStore> modes) {
    this.search = search;
    this.coordinator = coordinator;
    this.catalog = catalog;
    this.workspaces = workspaces;
    this.json = json;
    this.modes = modes;
  }

  @PostMapping
  public ResponseEntity<Object> handle(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace, @RequestBody JsonNode request) {
    if (!request.isObject() || !"2.0".equals(request.path("jsonrpc").asString(""))
        || !request.path("method").isString()) {
      return ResponseEntity.ok(error(null, -32600, "Invalid request"));
    }
    JsonNode id = request.get("id");
    String method = request.path("method").asString();
    if (id == null) {
      return ResponseEntity.accepted().build(); // a notification such as notifications/initialized
    }
    return ResponseEntity.ok(switch (method) {
      case "initialize" -> result(id, Map.of("protocolVersion", PROTOCOL, "capabilities", Map.of("tools", Map.of()),
          "serverInfo", Map.of("name", "genai-rag-mvp", "version", "1")));
      case "ping" -> result(id, Map.of());
      case "tools/list" -> result(id, Map.of("tools", tools(PaperImportAccess.allowed(authentication))));
      case "tools/call" -> call(id, request.path("params"), authentication, workspace);
      default -> error(id, -32601, "Method not found");
    });
  }

  private Object call(JsonNode id, JsonNode params, Authentication authentication, String workspace) {
    String tool = params.path("name").asString("");
    JsonNode arguments = params.path("arguments");
    if (!List.of("search_workspace", "ask", "catalog_search").contains(tool)) {
      return error(id, -32602, "Unknown tool");
    }
    try {
      String text = switch (tool) {
        case "search_workspace" -> search(workspaces.resolve(authentication, workspace), arguments);
        case "ask" -> ask(workspaces.resolve(authentication, workspace), arguments);
        default -> catalogSearch(authentication, arguments);
      };
      return result(id, Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", false));
    } catch (ResponseStatusException failure) {
      if (failure.getStatusCode().value() == 401 || failure.getStatusCode().value() == 403) throw failure;
      return result(id, Map.of("content", List.of(Map.of("type", "text", "text",
          String.valueOf(failure.getReason()))), "isError", true));
    } catch (IllegalArgumentException invalid) {
      return result(id, Map.of("content", List.of(Map.of("type", "text", "text", invalid.getMessage())),
          "isError", true));
    }
  }

  private String search(UUID workspaceId, JsonNode arguments) {
    String question = required(arguments, "query", 2_000);
    int limit = Math.min(MAX_RESULTS, Math.max(1, arguments.path("limit").asInt(5)));
    List<Map<String, Object>> hits = new ArrayList<>();
    for (var hit : search.search(workspaceId, question, limit)) {
      Map<String, Object> item = new java.util.LinkedHashMap<>();
      item.put("documentId", hit.documentId());
      item.put("source", hit.source());
      item.put("passage", hit.passage());
      if (hit.page() != null) item.put("page", hit.page());
      item.put("score", hit.score());
      item.put("text", hit.text());
      hits.add(item);
    }
    return write(Map.of("results", hits));
  }

  private String ask(UUID workspaceId, JsonNode arguments) {
    String question = required(arguments, "question", 10_000);
    var request = new ApiModels.QueryRequest(question, null, null, null);
    ApiModels.QueryResponse answer = coordinator.answer(QueryCommand.direct(request, workspaceId, AnswerProgress.NONE));
    List<Map<String, Object>> sources = new ArrayList<>();
    for (var source : answer.sources()) {
      sources.add(Map.of("source", source.source().substring(source.source().lastIndexOf('/') + 1),
          "passage", source.chunk() + 1, "excerpt", source.excerpt()));
    }
    return write(Map.of("answer", answer.answer(), "sources", sources));
  }

  /** The same rules as the web catalog search: full-access accounts only, and paused in read-only mode. */
  private String catalogSearch(Authentication authentication, JsonNode arguments) {
    if (!PaperImportAccess.allowed(authentication)) {
      throw new IllegalArgumentException("Catalog search needs an account with full access");
    }
    OperatingModeStore store = modes.getIfAvailable();
    OperatingModeStore.State state = store == null ? null : store.current();
    if (state != null && OperatingModeFilter.refused(state.mode(), "POST", "/api/catalog/search/stream")) {
      throw new IllegalArgumentException(OperatingModeFilter.message(state));
    }
    CatalogSearchService service = catalog.getIfAvailable();
    if (service == null) throw new IllegalArgumentException("Catalog search is not enabled on this server");
    var query = new CatalogQuery(required(arguments, "topic", 300), "", null, null,
        Math.min(CatalogQuery.MAX_LIMIT, Math.max(1, arguments.path("limit").asInt(4))), 1, null);
    var route = com.begics.rag.catalog.CatalogRoute.of(query);
    List<CatalogEntry> found = service.search(route.sources(), query, new CatalogSearchService.Listener() {
      @Override
      public void results(CatalogSource source, List<CatalogEntry> entries) {}

      @Override
      public void failed(CatalogSource source, String reason) {}
    });
    List<Map<String, Object>> results = new ArrayList<>();
    for (CatalogEntry entry : found) {
      results.add(Map.of("source", entry.source().label(), "title", entry.title(), "authors", entry.authors(),
          "year", entry.year() == null ? "" : entry.year(), "url", entry.url(), "snippet", entry.snippet()));
    }
    return write(Map.of("field", route.label(), "results", results));
  }

  private static String required(JsonNode arguments, String name, int max) {
    String value = arguments.path(name).asString("").strip();
    if (value.isEmpty()) throw new IllegalArgumentException("Argument '" + name + "' is required");
    if (value.length() > max) throw new IllegalArgumentException("Argument '" + name + "' is too long");
    return value;
  }

  /** Catalog search is listed only for callers who may use it. */
  private static List<Map<String, Object>> tools(boolean catalogSearch) {
    List<Map<String, Object>> tools = List.of(
        tool("search_workspace", "Search the workspace's indexed documents and return the best passages.",
            Map.of("query", string("What to look for"), "limit", Map.of("type", "integer", "minimum", 1,
                "maximum", MAX_RESULTS)), List.of("query")),
        tool("ask", "Ask a question about the workspace's documents; returns a grounded answer with its sources.",
            Map.of("question", string("The question")), List.of("question")),
        tool("catalog_search", "Search public catalogs (papers, law, medicine, code ...) for a topic; the field is "
            + "chosen from the topic. Results are links, not workspace content.",
            Map.of("topic", string("The topic"), "limit", Map.of("type", "integer", "minimum", 1,
                "maximum", CatalogQuery.MAX_LIMIT)), List.of("topic")));
    return catalogSearch ? tools : tools.stream().filter(tool -> !"catalog_search".equals(tool.get("name"))).toList();
  }

  private static Map<String, Object> tool(String name, String description, Map<String, Object> properties,
      List<String> required) {
    return Map.of("name", name, "description", description, "inputSchema",
        Map.of("type", "object", "properties", properties, "required", required));
  }

  private static Map<String, Object> string(String description) {
    return Map.of("type", "string", "description", description);
  }

  private String write(Object value) {
    return json.writeValueAsString(value);
  }

  private static Map<String, Object> result(JsonNode id, Object result) {
    return Map.of("jsonrpc", "2.0", "id", id, "result", result);
  }

  private static Map<String, Object> error(JsonNode id, int code, String message) {
    Map<String, Object> body = new java.util.LinkedHashMap<>();
    body.put("jsonrpc", "2.0");
    body.put("id", id);
    body.put("error", Map.of("code", code, "message", message));
    return body;
  }
}
