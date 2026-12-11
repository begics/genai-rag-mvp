package com.begics.adkrag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagQueryClientTest {
  private static final UUID WORKSPACE_ID = UUID.fromString("d9d9f048-d68f-4968-a508-a5ccbf7e69e3");
  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void sendsOnlyQuestionWithBearerAndWorkspaceAndReturnsCitations() throws Exception {
    AtomicReference<String> requestMethod = new AtomicReference<>();
    AtomicReference<String> requestPath = new AtomicReference<>();
    AtomicReference<String> authorization = new AtomicReference<>();
    AtomicReference<String> workspace = new AtomicReference<>();
    AtomicReference<String> requestBody = new AtomicReference<>();
    withServer(server -> {
      server.createContext("/api/query", exchange -> {
        requestMethod.set(exchange.getRequestMethod());
        requestPath.set(exchange.getRequestURI().getPath());
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        workspace.set(exchange.getRequestHeaders().getFirst("X-Workspace-ID"));
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        respond(exchange, 200, """
            {"answer":"The service stores relational data.","sources":[
              {"documentId":"doc-123","source":"notes.txt","chunk":2,"pageNumber":4,"excerpt":"not passed to the agent"}]}
            """);
      });
      RagQueryClient.ToolResult result = client(server).query("What stores relational data?");

      assertEquals("answered", result.status());
      assertEquals("The service stores relational data.", result.answer());
      assertEquals("POST", requestMethod.get());
      assertEquals("/api/query", requestPath.get());
      assertEquals("Bearer secret-access-token", authorization.get());
      assertEquals(WORKSPACE_ID.toString(), workspace.get());
      JsonNode body = JSON.readTree(requestBody.get());
      assertEquals("What stores relational data?", body.get("question").asText());
      assertEquals(1, body.size());
      String toolOutput = result.asToolOutput().toString();
      assertTrue(toolOutput.contains("notes.txt"));
      assertTrue(toolOutput.contains("doc-123"));
      assertFalse(toolOutput.contains("not passed to the agent"));
      assertTrue(toolOutput.contains("pageNumber=4"));
    });
  }

  @Test
  void emptySourcesAreAnExplicitAbstention() throws Exception {
    withServer(server -> {
      server.createContext("/api/query", exchange -> respond(exchange, 200,
          "{\"answer\":\"I could not find an answer in the indexed sources.\",\"sources\":[]}"));
      RagQueryClient.ToolResult result = client(server).query("Question without evidence");
      assertEquals("abstained", result.status());
      assertTrue(result.asToolOutput().get("instruction").toString().contains("Do not answer from general knowledge"));
      assertTrue(result.citations().isEmpty());
    });
  }

  @Test
  void agentQueryUsesAgentEndpointAndReturnsCompletedSteps() throws Exception {
    AtomicReference<String> requestPath = new AtomicReference<>();
    AtomicReference<String> requestBody = new AtomicReference<>();
    withServer(server -> {
      server.createContext("/api/agent/query", exchange -> {
        requestPath.set(exchange.getRequestURI().getPath());
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        respond(exchange, 200, """
            {"answer":"Contract B extends the term by six months.","sources":[
              {"documentId":"doc-456","source":"contract-b.pdf","chunk":7,"pageNumber":12,
               "excerpt":"not passed to the agent"}],
             "steps":[
              {"tool":"planner","status":"completed","title":"Plan the task",
               "detail":"Selected 2 workspace search queries.","durationMillis":125},
              {"tool":"workspace-search","status":"completed","title":"Search workspace knowledge",
               "detail":"Planned query: Contract B renewal term.","durationMillis":0}]}
            """);
      });

      RagQueryClient.ToolResult result = client(server).agentQuery(
          "Compare the renewal terms in contracts A and B.");

      assertEquals("answered", result.status());
      assertEquals("/api/agent/query", requestPath.get());
      JsonNode body = JSON.readTree(requestBody.get());
      assertEquals("Compare the renewal terms in contracts A and B.", body.get("question").asText());
      assertEquals(1, body.size());
      assertEquals(2, result.steps().size());
      assertEquals("planner", result.steps().getFirst().tool());
      assertTrue(result.asToolOutput().get("agentSteps").toString()
          .contains("Planned query: Contract B renewal term."));
      assertFalse(result.asToolOutput().toString().contains("not passed to the agent"));
    });
  }

  @Test
  void agentQueryRejectsMalformedAgentSteps() throws Exception {
    withServer(server -> {
      server.createContext("/api/agent/query", exchange -> respond(exchange, 200, """
          {"answer":"The renewal term is six months.","sources":[
            {"documentId":"doc-456","source":"contract-b.pdf","chunk":7,"pageNumber":12}],
           "steps":[{"tool":"planner","status":"completed"}]}
          """));

      RagQueryClient.ToolResult result = client(server).agentQuery("Compare the renewal terms.");

      assertEquals("error", result.status());
      assertTrue(result.message().contains("invalid response"));
    });
  }

  @Test
  void authorizationFailureDoesNotExposeBackendBodyOrToken() throws Exception {
    withServer(server -> {
      server.createContext("/api/query", exchange -> respond(exchange, 401,
          "secret backend detail and secret-access-token"));
      RagQueryClient.ToolResult result = client(server).query("Question");
      String toolOutput = result.asToolOutput().toString();
      assertEquals("error", result.status());
      assertTrue(toolOutput.contains("HTTP 401"));
      assertFalse(toolOutput.contains("secret backend detail"));
      assertFalse(toolOutput.contains("secret-access-token"));
    });
  }

  @Test
  void serverFailureDoesNotExposeBackendBody() throws Exception {
    withServer(server -> {
      server.createContext("/api/query", exchange -> respond(exchange, 500, "provider key leaked"));
      RagQueryClient.ToolResult result = client(server).query("Question");
      assertEquals("error", result.status());
      assertTrue(result.message().contains("HTTP 500"));
      assertFalse(result.asToolOutput().toString().contains("provider key leaked"));
    });
  }

  @Test
  void rejectsInsecureRemoteEndpointAndBearerPrefixedToken() {
    assertThrows(IllegalArgumentException.class, () -> new RagQueryClient(
        URI.create("http://rag.example.com"), "access-token", WORKSPACE_ID));
    assertThrows(IllegalArgumentException.class, () -> new RagQueryClient(
        URI.create("https://app.localhost"), "Bearer access-token", WORKSPACE_ID));
  }

  private static RagQueryClient client(HttpServer server) {
    return new RagQueryClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
        "secret-access-token", WORKSPACE_ID);
  }

  private static void withServer(ServerTest test) throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.start();
    try {
      test.run(server);
    } finally {
      server.stop(0);
    }
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }

  @FunctionalInterface
  private interface ServerTest {
    void run(HttpServer server) throws Exception;
  }
}
