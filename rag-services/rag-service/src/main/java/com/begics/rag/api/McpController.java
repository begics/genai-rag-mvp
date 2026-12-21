package com.begics.rag.api;

import com.begics.rag.catalog.CatalogEntry;
import com.begics.rag.catalog.CatalogQuery;
import com.begics.rag.catalog.CatalogSearchService;
import com.begics.rag.catalog.CatalogSource;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.service.AnswerProgress;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.store.DocumentStore;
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

  private final Retriever retriever;
  private final QueryCoordinator coordinator;
  private final ObjectProvider<CatalogSearchService> catalog;
  private final WorkspaceAccessService workspaces;
  private final ObjectMapper json;

  public McpController(Retriever retriever, QueryCoordinator coordinator, ObjectProvider<CatalogSearchService> catalog,
      WorkspaceAccessService workspaces, ObjectMapper json) {
    this.retriever = retriever;
    this.coordinator = coordinator;
    this.catalog = catalog;
    this.workspaces = workspaces;
    this.json = json;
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
      case "tools/list" -> result(id, Map.of("tools", tools()));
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
        default -> catalogSearch(arguments);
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
    var result = retriever.retrieve(new RetrievalRequest(question, List.of(question), workspaceId,
        new DocumentStore.DocumentFilter(null, null), null));
    List<Map<String, Object>> hits = new ArrayList<>();
    for (var chunk : result.chunks().stream().limit(limit).toList()) {
      Map<String, Object> hit = new java.util.LinkedHashMap<>();
      hit.put("documentId", chunk.documentId());
      hit.put("source", chunk.source().substring(chunk.source().lastIndexOf('/') + 1));
      hit.put("passage", chunk.chunk() + 1);
      if (chunk.pageNumber() != null) hit.put("page", chunk.pageNumber());
      hit.put("score", chunk.score());
      hit.put("text", chunk.content());
      hits.add(hit);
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

  private String catalogSearch(JsonNode arguments) {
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

  private static List<Map<String, Object>> tools() {
    return List.of(
        tool("search_workspace", "Search the workspace's indexed documents and return the best passages.",
            Map.of("query", string("What to look for"), "limit", Map.of("type", "integer", "minimum", 1,
                "maximum", MAX_RESULTS)), List.of("query")),
        tool("ask", "Ask a question about the workspace's documents; returns a grounded answer with its sources.",
            Map.of("question", string("The question")), List.of("question")),
        tool("catalog_search", "Search public catalogs (papers, law, medicine, code ...) for a topic; the field is "
            + "chosen from the topic. Results are links, not workspace content.",
            Map.of("topic", string("The topic"), "limit", Map.of("type", "integer", "minimum", 1,
                "maximum", CatalogQuery.MAX_LIMIT)), List.of("topic")));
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
