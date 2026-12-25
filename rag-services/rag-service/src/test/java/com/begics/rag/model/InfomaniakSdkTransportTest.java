package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class InfomaniakSdkTransportTest {
  private static final String CHAT = """
      {"id":"test","object":"chat.completion","created":123,"model":"model",
       "choices":[{"index":0,"message":{"role":"assistant","content":"Hello"},"finish_reason":"stop"}],
       "usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}
      """;
  private static final String STREAM = """
      data: {"id":"test","object":"chat.completion.chunk","created":123,"model":"model","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello world"},"finish_reason":null}]}

      data: {"id":"test","object":"chat.completion.chunk","created":123,"model":"model","choices":[],"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}

      data: [DONE]

      """;
  private static final String EMBEDDING = """
      {"object":"list","model":"model","data":[{"object":"embedding","index":0,"embedding":[0.1,0.2,0.3]}],
       "usage":{"prompt_tokens":2,"total_tokens":2}}
      """;

  @Test
  void sendsConfiguredDimensionsInQwenEmbeddingRequest() throws Exception {
    AtomicReference<String> requestBody = new AtomicReference<>();
    HttpServer server = server(exchange -> {
      requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      String vector = String.join(",", java.util.Collections.nCopies(800, "0.1"));
      respond(exchange, 200, "{\"object\":\"list\",\"model\":\"model\",\"data\":["
          + "{\"object\":\"embedding\",\"index\":0,\"embedding\":[" + vector + "]}],"
          + "\"usage\":{\"prompt_tokens\":2,\"total_tokens\":2}}", "application/json");
    });
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    when(recorder.start("embeddings", "Qwen/Qwen3-Embedding-8B", false)).thenReturn(UUID.randomUUID());
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        1, "test-key", "model", "model", "Qwen/Qwen3-Embedding-8B", "model", 800, 512);
    try (var sdk = sdk(server, 0)) {
      var tracing = new DefaultListableBeanFactory().getBeanProvider(TraceOperations.class);
      var model = new InfomaniakAiModels().infomaniakEmbeddingModel(properties,
          new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 4),
          tracing, recorder, sdk);
      assertThat(model.embed("text")).hasSize(800);
      assertThat(new tools.jackson.databind.ObjectMapper().readTree(requestBody.get())
          .path("dimensions").asInt()).isEqualTo(800);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void countsSynchronousRetriesAndEmbeddingCallsWithoutSendingCorrelationHeaders() throws Exception {
    AtomicInteger chats = new AtomicInteger();
    AtomicInteger embeddings = new AtomicInteger();
    AtomicInteger forbiddenHeaders = new AtomicInteger();
    HttpServer server = server(exchange -> {
      if (exchange.getRequestHeaders().keySet().stream().anyMatch(header ->
          header.toLowerCase(java.util.Locale.ROOT).startsWith("x-rag-"))) {
        forbiddenHeaders.incrementAndGet();
      }
      if (exchange.getRequestURI().getPath().endsWith("/embeddings")) {
        embeddings.incrementAndGet();
        respond(exchange, 200, EMBEDDING, "application/json");
      } else if (chats.incrementAndGet() <= 2) {
        exchange.getResponseHeaders().set("Retry-After-Ms", "1");
        respond(exchange, 429, "{\"error\":{\"message\":\"retry\"}}", "application/json");
      } else {
        respond(exchange, 200, CHAT, "application/json");
      }
    });
    UUID chatId = UUID.randomUUID();
    UUID embeddingId = UUID.randomUUID();
    UUID batchId = UUID.randomUUID();
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    when(recorder.start("chat", "model", false)).thenReturn(chatId);
    when(recorder.start("embeddings", "model", false)).thenReturn(embeddingId, batchId);
    try (var sdk = sdk(server, 2)) {
      var model = chat(sdk, recorder);
      assertThat(model.answer("question", "context")).isEqualTo("Hello");
      var tracing = new DefaultListableBeanFactory().getBeanProvider(TraceOperations.class);
      var embeddingModel = new InfomaniakAiModels().infomaniakEmbeddingModel(properties(),
          new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 4),
          tracing, recorder, sdk);
      assertThat(embeddingModel.embed("text")).hasSize(3);
      assertThat(embeddingModel.embedAll(java.util.List.of("text"))).hasSize(1);
      assertThat(chats).hasValue(3);
      assertThat(embeddings).hasValue(2);
      assertThat(forbiddenHeaders).hasValue(0);
      verify(recorder).finish(chatId, true, 11L, 7L, 3L);
      verify(recorder).finish(embeddingId, true, 2L, 0L, 1L);
      verify(recorder).finish(batchId, true, 2L, 0L, 1L);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void asksForScreeningRoomAndStillReturnsAnAnswerCutOffByTheLimit() throws Exception {
    AtomicReference<String> request = new AtomicReference<>();
    HttpServer server = server(exchange -> {
      request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      respond(exchange, 200, CHAT.replace("\"stop\"", "\"length\""), "application/json");
    });
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    when(recorder.start("chat", "model", false)).thenReturn(UUID.randomUUID());
    try (var sdk = sdk(server, 0)) {
      var screening = InfomaniakAiModels.structuredChatModel(
          InfomaniakAiModels.screeningProperties(properties()), "model", new ProviderTextRedactor(),
          new ProviderCallLimiter(new SimpleMeterRegistry(), 4), TraceOperations.noop(), recorder, sdk);

      assertThat(screening.answerWithSchema("instructions", "context", "{\"type\":\"object\"}"))
          .isEqualTo("Hello");
      assertThat(request.get()).contains("\"max_completion_tokens\":2048");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void countsAsynchronousStreamRetryAndMarksCancelledStreamsUnknown() throws Exception {
    AtomicInteger attempts = new AtomicInteger();
    HttpServer server = server(exchange -> {
      if (attempts.incrementAndGet() == 1) {
        exchange.getResponseHeaders().set("Retry-After-Ms", "1");
        respond(exchange, 429, "{\"error\":{\"message\":\"retry\"}}", "application/json");
      } else {
        respond(exchange, 200, STREAM, "text/event-stream");
      }
    });
    UUID success = UUID.randomUUID();
    UUID cancelled = UUID.randomUUID();
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    when(recorder.start("chat", "model", false)).thenReturn(success, cancelled);
    try (var sdk = sdk(server, 1)) {
      var model = chat(sdk, recorder);
      assertThat(model.answer("question", "context", ignored -> {})).isEqualTo("Hello world");
      verify(recorder).finish(success, true, 11L, 7L, 2L);

      assertThatThrownBy(() -> model.answer("question", "context", ignored -> {
        throw new IllegalStateException("reader left");
      })).hasMessage("reader left");
      verify(recorder).finish(cancelled, false, null, null, null);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void countsFailedSynchronousRetriesButKeepsFailedStreamCountsUnknown() throws Exception {
    AtomicInteger attempts = new AtomicInteger();
    HttpServer server = server(exchange -> {
      attempts.incrementAndGet();
      exchange.getResponseHeaders().set("Retry-After-Ms", "1");
      respond(exchange, 429, "{\"error\":{\"message\":\"retry\"}}", "application/json");
    });
    UUID sync = UUID.randomUUID();
    UUID stream = UUID.randomUUID();
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    when(recorder.start("chat", "model", false)).thenReturn(sync, stream);
    try (var sdk = sdk(server, 1)) {
      var model = chat(sdk, recorder);
      assertThatThrownBy(() -> model.answer("question", "context")).isInstanceOf(RuntimeException.class);
      verify(recorder).finish(sync, false, null, null, 2L);
      assertThatThrownBy(() -> model.answer("question", "context", ignored -> {}))
          .isInstanceOf(RuntimeException.class);
      verify(recorder).finish(stream, false, null, null, null);
      assertThat(attempts).hasValue(4);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void isolatesConcurrentCallsWithDifferentRetryCounts() throws Exception {
    AtomicInteger retried = new AtomicInteger();
    CountDownLatch arrived = new CountDownLatch(2);
    var serverExecutor = Executors.newCachedThreadPool();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(serverExecutor);
    server.createContext("/v1/chat/completions", exchange -> {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      boolean retry = body.contains("retry-this");
      if (!retry || retried.incrementAndGet() == 1) {
        arrived.countDown();
        try {
          if (!arrived.await(5, TimeUnit.SECONDS)) {
            throw new IOException("requests did not overlap");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IOException(interrupted);
        }
      }
      if (retry && retried.get() == 1) {
        exchange.getResponseHeaders().set("Retry-After-Ms", "1");
        respond(exchange, 429, "{\"error\":{\"message\":\"retry\"}}", "application/json");
      } else {
        respond(exchange, 200, STREAM, "text/event-stream");
      }
    });
    server.start();
    UUID fast = UUID.randomUUID();
    UUID slow = UUID.randomUUID();
    ProviderUsageRecorder fastRecorder = Mockito.mock(ProviderUsageRecorder.class);
    ProviderUsageRecorder slowRecorder = Mockito.mock(ProviderUsageRecorder.class);
    when(fastRecorder.start("chat", "model", false)).thenReturn(fast);
    when(slowRecorder.start("chat", "model", false)).thenReturn(slow);
    try (var sdk = sdk(server, 1); var workers = Executors.newFixedThreadPool(2)) {
      var first = workers.submit(() -> chat(sdk, fastRecorder).answer("fast", "context", ignored -> {}));
      var second = workers.submit(() -> chat(sdk, slowRecorder).answer("retry-this", "context", ignored -> {}));
      assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo("Hello world");
      assertThat(second.get(15, TimeUnit.SECONDS)).isEqualTo("Hello world");
      verify(fastRecorder).finish(fast, true, 11L, 7L, 1L);
      verify(slowRecorder).finish(slow, true, 11L, 7L, 2L);
    } finally {
      server.stop(0);
      serverExecutor.shutdownNow();
    }
  }

  /** The transport allows 10 s; structured and embedding calls must stop at their own limit, answers must not. */
  @Test
  void shortCallsStopAtTheirOwnTimeLimitAndWrittenAnswersKeepTheRequestTimeout() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    var threads = Executors.newCachedThreadPool();
    AtomicInteger answers = new AtomicInteger();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(threads);
    server.createContext("/v1/", exchange -> {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      if (body.contains("written answer")) {
        answers.incrementAndGet();
        respond(exchange, 200, CHAT, "application/json");
        return;
      }
      try {
        release.await(30, TimeUnit.SECONDS);
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
      }
      exchange.close();
    });
    server.start();
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    var limits = properties().withTimeouts(InfomaniakAiModels.CallTimeouts.all(Duration.ofMillis(300)));
    var limiter = new ProviderCallLimiter(new SimpleMeterRegistry(), 4);
    try (var sdk = sdk(server, 0)) {
      var chat = InfomaniakAiModels.structuredChatModel(limits, "model", new ProviderTextRedactor(), limiter,
          TraceOperations.noop(), recorder, sdk);
      var embeddings = new InfomaniakAiModels().infomaniakEmbeddingModel(limits, new ProviderTextRedactor(), limiter,
          new DefaultListableBeanFactory().getBeanProvider(TraceOperations.class), recorder, sdk);
      org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
        assertThatThrownBy(() -> chat.answerWithSchema("i", "c", "{\"type\":\"object\"}")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> embeddings.embed("text")).isInstanceOf(RuntimeException.class);
      });
      assertThat(chat.answer("written answer", "c")).isEqualTo("Hello");
      assertThat(answers).hasValue(1);
    } finally {
      release.countDown();
      server.stop(0);
      threads.shutdownNow();
    }
  }

  private static StructuredChatModel chat(InfomaniakSdkTransport sdk, ProviderUsageRecorder recorder) {
    return InfomaniakAiModels.structuredChatModel(properties(), "model", new ProviderTextRedactor(),
        new ProviderCallLimiter(new SimpleMeterRegistry(), 4), TraceOperations.noop(), recorder, sdk);
  }

  private static InfomaniakAiModels.InfomaniakAiProperties properties() {
    return new InfomaniakAiModels.InfomaniakAiProperties(
        1, "test-key", "model", "model", "model", "model", 3, 512);
  }

  private static InfomaniakSdkTransport sdk(HttpServer server, int retries) {
    return new InfomaniakSdkTransport("http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
        "test-key", Duration.ofSeconds(10), retries);
  }

  private static HttpServer server(com.sun.net.httpserver.HttpHandler handler) throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/v1/", handler);
    server.start();
    return server;
  }

  private static void respond(HttpExchange exchange, int status, String body, String contentType) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", contentType);
    exchange.sendResponseHeaders(status, bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }
}
