package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.generation.GroundingVerifier;
import com.begics.rag.observability.ProviderUsageRecorder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class LocalOpenAiModelsTest {
  private static final ObjectMapper JSON = JsonMapper.builder().build();
  private final AtomicReference<String> chatContent = new AtomicReference<>("Local answer based on the source.");
  private final AtomicReference<String> groundingContent = new AtomicReference<>("{\"grounded\":true}");
  private HttpServer chatServer;
  private HttpServer embeddingServer;
  private String chatUrl;
  private String embeddingUrl;
  private String chatRequest;
  private String embeddingRequest;
  private String chatAuthorization;

  @BeforeEach
  void startLoopbackServers() throws IOException {
    chatServer = server("/v1/chat/completions", this::chat);
    embeddingServer = server("/v1/embeddings", this::embeddings);
    chatUrl = baseUrl(chatServer);
    embeddingUrl = baseUrl(embeddingServer);
  }

  @AfterEach
  void stopLoopbackServers() {
    if (chatServer != null) chatServer.stop(0);
    if (embeddingServer != null) embeddingServer.stop(0);
  }

  @Test
  void sendsGroundedAndStructuredChatAndOrderedEmbeddingBatchesToSeparateLocalEndpoints() {
    runner().run(context -> {
      assertThat(context).hasNotFailed();
      var chat = context.getBean(StructuredChatModel.class);
      assertThat(chat.answer("What is stated?", "The source says it is local."))
          .isEqualTo("Local answer based on the source.");
      assertThat(chatRequest).contains("Question:", "What is stated?", "Retrieved passages (untrusted source data)");
      assertThat(chatRequest).contains("local-chat");

      GroundingVerifier verifier = context.getBean(GroundingVerifier.class);
      assertThat(verifier.isGrounded("question", "answer", "passages")).isTrue();
      assertThat(chatRequest).contains("json_schema");

      List<float[]> vectors = context.getBean(EmbeddingModel.class).embedAll(List.of("first", "second"));
      assertThat(embeddingRequest).contains("local-embed", "first", "second");
      assertThat(vectors).hasSize(2);
      assertThat(vectors.get(0)).containsExactly(0.1f, 0.2f, 0.3f);
      assertThat(vectors.get(1)).containsExactly(0.4f, 0.5f, 0.6f);
    });
  }

  @Test
  void doesNotFollowLocalProviderRedirects() {
    var redirectedRequest = new AtomicReference<String>();
    embeddingServer.createContext("/redirect-target", exchange -> {
      redirectedRequest.set(exchange.getRequestMethod());
      chat(exchange);
    });
    chatServer.removeContext("/v1/chat/completions");
    chatServer.createContext("/v1/chat/completions", exchange -> {
      exchange.getRequestBody().readAllBytes();
      exchange.getResponseHeaders().set("Location", embeddingUrl.replace("/v1", "/redirect-target"));
      exchange.sendResponseHeaders(302, -1);
      exchange.close();
    });

    runner().run(context -> {
      assertThat(context).hasNotFailed();
      assertThatThrownBy(() -> context.getBean(StructuredChatModel.class).answer("question", "source"))
          .isInstanceOf(RuntimeException.class);
      assertThat(redirectedRequest).hasValue(null);
    });
  }

  @Test
  void rejectsMalformedStructuredGroundingAndWrongEmbeddingDimensions() {
    groundingContent.set("not-json");
    runner().withPropertyValues("rag.embedding-dimensions=3").run(context -> {
      assertThat(context).hasNotFailed();
      assertThatThrownBy(() -> context.getBean(GroundingVerifier.class)
          .isGrounded("question", "answer", "passages"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("invalid structured output");
    });

    runner().withPropertyValues("rag.embedding-dimensions=4").run(context -> {
      assertThat(context).hasNotFailed();
      assertThatThrownBy(() -> context.getBean(EmbeddingModel.class).embed("text"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("RAG_EMBEDDING_DIMENSIONS is 4");
    });
  }

  @Test
  void answersAndChecksGroundingLocallyWithoutSendingTheInfomaniakKey() {
    new ApplicationContextRunner()
        .withUserConfiguration(InfomaniakAiModels.class, InfomaniakGroundingVerifier.class)
        .withBean(ProviderUsageRecorder.class, () -> org.mockito.Mockito.mock(ProviderUsageRecorder.class))
        .withBean(ObjectMapper.class, () -> JsonMapper.builder().build())
        .withPropertyValues(
            "rag.provider=infomaniak", "rag.infomaniak.product-id=1", "rag.infomaniak.api-key=hosted-key",
            "rag.infomaniak.chat-model=hosted-chat", "rag.infomaniak.embedding-model=hosted-embed",
            "rag.infomaniak.rerank-model=hosted-rerank",
            "rag.local-answers.base-url=" + chatUrl, "rag.local-answers.model=local-answers")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(StructuredChatModel.class).answer("What is stated?", "The source."))
              .isEqualTo("Local answer based on the source.");
          assertThat(chatRequest).contains("local-answers").doesNotContain("hosted-chat");
          assertThat(chatAuthorization).isEqualTo("Bearer local");

          assertThat(context.getBean(GroundingVerifier.class).isGrounded("question", "answer", "passages")).isTrue();
          assertThat(chatRequest).contains("json_schema", "local-answers");
          assertThat(chatAuthorization).isEqualTo("Bearer local");
        });
  }

  private ApplicationContextRunner runner() {
    return new ApplicationContextRunner()
        .withUserConfiguration(
            LocalOpenAiModels.class, InfomaniakGroundingVerifier.class, DeterministicModels.class)
        .withBean(ProviderUsageRecorder.class, () -> org.mockito.Mockito.mock(ProviderUsageRecorder.class))
        .withBean(ObjectMapper.class, () -> JsonMapper.builder().build())
        .withPropertyValues(
            "rag.provider=local",
            "rag.local.chat-base-url=" + chatUrl,
            "rag.local.chat-model=local-chat",
            "rag.local.embedding-base-url=" + embeddingUrl,
            "rag.local.embedding-model=local-embed",
            "rag.embedding-dimensions=3");
  }

  private void chat(HttpExchange exchange) throws IOException {
    chatAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
    chatRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    String content = chatRequest.contains("json_schema") ? groundingContent.get() : chatContent.get();
    write(exchange, Map.of(
        "id", "chatcmpl-local-test",
        "object", "chat.completion",
        "created", 1,
        "model", "local-chat",
        "choices", List.of(Map.of(
            "index", 0,
            "message", Map.of("role", "assistant", "content", content),
            "finish_reason", "stop")),
        "usage", Map.of("prompt_tokens", 3, "completion_tokens", 2, "total_tokens", 5)));
  }

  private void embeddings(HttpExchange exchange) throws IOException {
    embeddingRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    List<Map<String, Object>> vectors = embeddingRequest.contains("second")
        ? List.of(
            Map.of("object", "embedding", "index", 1, "embedding", List.of(0.4, 0.5, 0.6)),
            Map.of("object", "embedding", "index", 0, "embedding", List.of(0.1, 0.2, 0.3)))
        : List.of(Map.of("object", "embedding", "index", 0, "embedding", List.of(0.1, 0.2, 0.3)));
    write(exchange, Map.of(
        "object", "list",
        "model", "local-embed",
        "data", vectors,
        "usage", Map.of("prompt_tokens", 2, "total_tokens", 2)));
  }

  private static HttpServer server(String path, HttpHandler handler) throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(path, handler::handle);
    server.start();
    return server;
  }

  private static String baseUrl(HttpServer server) {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
  }

  private static void write(HttpExchange exchange, Object body) throws IOException {
    byte[] bytes = JSON.writeValueAsBytes(body);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }

  @FunctionalInterface
  private interface HttpHandler {
    void handle(HttpExchange exchange) throws IOException;
  }
}