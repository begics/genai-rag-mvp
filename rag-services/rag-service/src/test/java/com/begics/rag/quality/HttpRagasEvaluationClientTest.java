package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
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

  private static final String TOKEN = "01234567890123456789012345678901";

  private HttpServer server(int status, String body, AtomicReference<String> path) throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      path.set(exchange.getRequestURI().toString());
      byte[] response = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, response.length == 0 ? -1 : response.length);
      if (response.length > 0) exchange.getResponseBody().write(response);
      exchange.close();
    });
    server.start();
    return server;
  }

  private static HttpRagasEvaluationClient client(HttpServer server) {
    return new HttpRagasEvaluationClient(
        RestClient.builder(), "http://127.0.0.1:" + server.getAddress().getPort() + "/", TOKEN);
  }

  private static void assertFailure(Runnable call, HttpStatus status, String reason) {
    assertThatThrownBy(call::run).isInstanceOfSatisfying(ResponseStatusException.class, failure -> {
      assertThat(failure.getStatusCode()).isEqualTo(status);
      assertThat(failure.getReason()).isEqualTo(reason);
    });
  }

  @Test
  void listsAndFetchesJobsForTheWorkspace() throws Exception {
    AtomicReference<String> path = new AtomicReference<>();
    HttpServer server = server(200, "{\"id\":\"job-1\",\"status\":\"COMPLETED\"}", path);
    try {
      UUID workspace = UUID.randomUUID();
      UUID job = UUID.randomUUID();
      var client = client(server);

      assertThat(client.list(workspace).path("status").stringValue()).isEqualTo("COMPLETED");
      assertThat(path.get()).isEqualTo("/api/jobs?workspaceId=" + workspace);
      assertThat(client.get(workspace, job).path("id").stringValue()).isEqualTo("job-1");
      assertThat(path.get()).isEqualTo("/api/jobs/" + job + "?workspaceId=" + workspace);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void keepsTheServiceStatusAndHidesItsBody() throws Exception {
    AtomicReference<String> path = new AtomicReference<>();
    HttpServer server = server(404, "{\"detail\":\"secret internal detail\"}", path);
    try {
      assertFailure(() -> client(server).get(UUID.randomUUID(), UUID.randomUUID()),
          HttpStatus.NOT_FOUND, "RAGAS evaluation service rejected the evaluation");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void mapsAnUnknownStatusAndAnEmptyBodyToBadGateway() throws Exception {
    AtomicReference<String> path = new AtomicReference<>();
    HttpServer unknown = server(599, "{}", path);
    try {
      assertFailure(() -> client(unknown).list(UUID.randomUUID()),
          HttpStatus.BAD_GATEWAY, "RAGAS evaluation service rejected the evaluation");
    } finally {
      unknown.stop(0);
    }
    HttpServer empty = server(204, "", path);
    try {
      assertFailure(() -> client(empty).list(UUID.randomUUID()),
          HttpStatus.BAD_GATEWAY, "RAGAS evaluation service returned an empty response");
    } finally {
      empty.stop(0);
    }
  }

  @Test
  void reportsAnUnreachableService() throws Exception {
    HttpServer closed = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    int port = closed.getAddress().getPort();
    closed.stop(0);
    var timeouts = new SimpleClientHttpRequestFactory();
    timeouts.setConnectTimeout(1_000);
    timeouts.setReadTimeout(1_000);
    var client = new HttpRagasEvaluationClient(
        RestClient.builder().requestFactory(timeouts), "http://127.0.0.1:" + port, TOKEN);

    assertFailure(() -> client.list(UUID.randomUUID()),
        HttpStatus.BAD_GATEWAY, "RAGAS evaluation service request failed");
  }

  @Test
  void refusesToCallWithoutABaseUrlOrAStrongToken() {
    assertFailure(() -> new HttpRagasEvaluationClient(RestClient.builder(), "", TOKEN).list(UUID.randomUUID()),
        HttpStatus.SERVICE_UNAVAILABLE, "RAGAS evaluation service is not configured");
    assertFailure(() -> new HttpRagasEvaluationClient(RestClient.builder(), "http://ragas:8000", " short ")
            .list(UUID.randomUUID()),
        HttpStatus.SERVICE_UNAVAILABLE, "RAGAS evaluation service is not configured");
    assertFailure(() -> new HttpRagasEvaluationClient(RestClient.builder(), null, null).list(UUID.randomUUID()),
        HttpStatus.SERVICE_UNAVAILABLE, "RAGAS evaluation service is not configured");
  }

  @Test
  void rejectsBaseUrlsThatCouldLeakTheTokenOrChangeTheTarget() {
    for (String unsafe : List.of("ragas:8000", "ftp://ragas", "http://user:pw@ragas", "http://ragas?x=1",
        "http://ragas#fragment", "not a url")) {
      assertThatThrownBy(() -> new HttpRagasEvaluationClient(RestClient.builder(), unsafe, TOKEN))
          .as(unsafe).isInstanceOf(IllegalStateException.class)
          .hasMessage("RAGAS_BASE_URL must be an HTTP(S) base URL");
    }
    assertThat(new HttpRagasEvaluationClient(RestClient.builder(), " http://ragas:8000/// ", TOKEN)).isNotNull();
  }
}
