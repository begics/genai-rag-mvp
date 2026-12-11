package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class HttpRagasEvaluationClientTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void sendsWorkspaceTokenAndRecordsToPrivateService() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicReference<String> authorization = new AtomicReference<>();
    AtomicReference<String> body = new AtomicReference<>();
    server.createContext("/api/jobs", exchange -> {
      authorization.set(exchange.getRequestHeaders().getFirst("X-Ragas-Service-Token"));
      body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] response = "{\"id\":\"job-1\",\"status\":\"QUEUED\"}"
          .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(202, response.length);
      exchange.getResponseBody().write(response);
      exchange.close();
    });
    server.start();
    try {
      UUID workspace = UUID.randomUUID();
      JsonNode record = JSON.readTree("""
          {"user_input":"Question?","response":"Answer.",
           "retrieved_contexts":["Evidence."],"reference":"Reference."}
          """);
      HttpRagasEvaluationClient client = new HttpRagasEvaluationClient(
          RestClient.builder(),
          "http://127.0.0.1:" + server.getAddress().getPort(),
          "01234567890123456789012345678901");

      JsonNode result = client.start(workspace, "hslu", List.of(record));

      assertThat(result.path("status").stringValue()).isEqualTo("QUEUED");
      assertThat(authorization.get()).isEqualTo("01234567890123456789012345678901");
      JsonNode request = JSON.readTree(body.get());
      assertThat(request.path("workspaceId").stringValue()).isEqualTo(workspace.toString());
      assertThat(request.path("dataset").stringValue()).isEqualTo("hslu");
      assertThat(request.path("records")).isEqualTo(JSON.valueToTree(List.of(record)));
    } finally {
      server.stop(0);
    }
  }
}
