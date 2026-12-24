package com.begics.rag.model;

import com.begics.rag.failure.CapacityExceededException;
import com.begics.rag.observability.ProviderUsageRecorder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic loopback fault-injection harness (P9, M6 LLMOps / RQ4) that replays HTTP 429 rate limits, HTTP 503
 * outages, connection drops, and slow outages through {@link InfomaniakSdkTransport}, {@link LocalOpenAiHttpClient},
 * {@link ProviderCallLimiter}, and {@link ProviderUsageCall}. Kept in test scope so no fault-injection toggle exists
 * in production code.
 */
final class ProviderIncidentReplay implements AutoCloseable {
  static final Path REPORT = Path.of("target", "provider-incident-replay-report.json");
  private static final ObjectMapper JSON = JsonMapper.builder().build();

  enum Fault {
    OK,
    RATE_LIMIT_429,
    OUTAGE_503,
    IO_FAILURE,
    SLOW_OUTAGE_503
  }

  enum Outcome {
    ANSWERED,
    RATE_LIMITED_503,
    /** A provider outage or I/O failure, answered as a retryable 503 (before 2026-12-24 an internal error). */
    UNAVAILABLE_503,
    OUTAGE_ERROR,
    IO_ERROR,
    REJECTED_BUSY
  }

  record MetricsSnapshot(double calls, double errors, double rateLimited, double rejected, double active) {}

  record StepResult(
      String phase,
      int step,
      Fault plannedFault,
      Outcome outcome,
      int httpAttempts,
      long latencyMillis,
      String detail,
      MetricsSnapshot metrics) {}

  record ReplayReport(
      String model,
      int maxRetries,
      int maxConcurrentCalls,
      List<StepResult> steps,
      Map<String, Object> summary) {}

  private final HttpServer server;
  private final Deque<Fault> queue = new ArrayDeque<>();
  private final AtomicInteger serverAttempts = new AtomicInteger();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final ProviderCallLimiter limiter;
  private final InfomaniakSdkTransport transport;
  private final StructuredChatModel chat;
  private final int maxRetries;
  private final int maxConcurrentCalls;
  private final long slowDelayMillis;

  ProviderIncidentReplay(int maxRetries, int maxConcurrentCalls, long slowDelayMillis) throws IOException {
    this.maxRetries = maxRetries;
    this.maxConcurrentCalls = maxConcurrentCalls;
    this.slowDelayMillis = slowDelayMillis;
    this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    this.server.createContext("/v1/chat/completions", this::handle);
    this.server.start();

    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    this.limiter = new ProviderCallLimiter(meters, maxConcurrentCalls);
    this.transport = new InfomaniakSdkTransport(
        baseUrl, "local", Duration.ofSeconds(5), maxRetries, new LocalOpenAiHttpClient(Duration.ofSeconds(5)));
    var properties = new LocalOpenAiModels.LocalOpenAiProperties(
        baseUrl, "local", "replay-chat",
        baseUrl, "local", "replay-embed",
        3, Duration.ofSeconds(5), maxRetries, 128);
    ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
    ProviderTextRedactor redactor = new ProviderTextRedactor();
    var transports = new LocalOpenAiModels.LocalOpenAiTransports(transport, transport);
    var tracingProvider = new org.springframework.beans.factory.support.StaticListableBeanFactory()
        .getBeanProvider(com.begics.rag.observability.TraceOperations.class);
    this.chat = new LocalOpenAiModels().localChatModel(
        properties, transports, redactor, limiter, tracingProvider, recorder);
  }

  void enqueue(Fault... faults) {
    synchronized (queue) {
      for (Fault fault : faults) {
        queue.addLast(fault);
      }
    }
  }

  int totalServerAttempts() {
    return serverAttempts.get();
  }

  MetricsSnapshot snapshot() {
    return new MetricsSnapshot(
        timerCount(meters, "rag.provider.calls", "chat"),
        counterCount(meters, "rag.provider.errors", "chat"),
        counterCount(meters, "rag.provider.rate_limited", "chat"),
        counterCount(meters, "rag.provider.rejected", "chat"),
        meters.get("rag.provider.active").gauge().value());
  }

  StepResult runStep(String phase, int step, Fault plannedFault) {
    int attemptsBefore = serverAttempts.get();
    long start = System.nanoTime();
    Outcome outcome;
    String detail;
    try {
      String answer = chat.answer("What is the incident status?", "Status is healthy.");
      outcome = Outcome.ANSWERED;
      detail = answer;
    } catch (CapacityExceededException busy) {
      String message = busy.getReason() == null ? busy.getMessage() : busy.getReason();
      outcome = message != null && message.contains("provider is busy") ? Outcome.RATE_LIMITED_503
          : message != null && message.contains("provider is not reachable") ? Outcome.UNAVAILABLE_503
          : Outcome.REJECTED_BUSY;
      detail = message;
    } catch (com.openai.errors.OpenAIIoException io) {
      outcome = Outcome.IO_ERROR;
      detail = io.getClass().getSimpleName();
    } catch (RuntimeException failure) {
      outcome = isIoCause(failure) ? Outcome.IO_ERROR : Outcome.OUTAGE_ERROR;
      detail = failure.getClass().getSimpleName();
    }
    long latencyMillis = (System.nanoTime() - start) / 1_000_000L;
    int httpAttempts = serverAttempts.get() - attemptsBefore;
    return new StepResult(phase, step, plannedFault, outcome, httpAttempts, latencyMillis, detail, snapshot());
  }

  ReplayReport buildReport(List<StepResult> steps) {
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("totalSteps", steps.size());
    summary.put("answered", steps.stream().filter(s -> s.outcome() == Outcome.ANSWERED).count());
    summary.put("rateLimited503", steps.stream().filter(s -> s.outcome() == Outcome.RATE_LIMITED_503).count());
    summary.put("unavailable503", steps.stream().filter(s -> s.outcome() == Outcome.UNAVAILABLE_503).count());
    summary.put("outageErrors", steps.stream().filter(s -> s.outcome() == Outcome.OUTAGE_ERROR).count());
    summary.put("ioErrors", steps.stream().filter(s -> s.outcome() == Outcome.IO_ERROR).count());
    summary.put("rejectedBusy", steps.stream().filter(s -> s.outcome() == Outcome.REJECTED_BUSY).count());
    summary.put("finalActivePermits", snapshot().active());
    summary.put("totalHttpAttempts", serverAttempts.get());
    return new ReplayReport("replay-chat", maxRetries, maxConcurrentCalls, steps, summary);
  }

  static void writeReport(ReplayReport report) throws IOException {
    Files.createDirectories(REPORT.getParent());
    Files.writeString(REPORT, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
  }

  private void handle(HttpExchange exchange) throws IOException {
    exchange.getRequestBody().readAllBytes();
    serverAttempts.incrementAndGet();
    Fault fault;
    synchronized (queue) {
      fault = queue.isEmpty() ? Fault.OK : queue.removeFirst();
    }
    switch (fault) {
      case OK -> writeJson(exchange, 200, null, Map.of(
          "id", "chatcmpl-replay-ok",
          "object", "chat.completion",
          "created", 1,
          "model", "replay-chat",
          "choices", List.of(Map.of(
              "index", 0,
              "message", Map.of("role", "assistant", "content", "Healthy response."),
              "finish_reason", "stop")),
          "usage", Map.of("prompt_tokens", 4, "completion_tokens", 2, "total_tokens", 6)));
      case RATE_LIMIT_429 -> writeJson(exchange, 429, "1", Map.of(
          "error", Map.of("message", "Rate limit exceeded", "type", "rate_limit_error")));
      case OUTAGE_503 -> writeJson(exchange, 503, null, Map.of(
          "error", Map.of("message", "upstream-secret-node-down", "type", "server_error")));
      case SLOW_OUTAGE_503 -> {
        try {
          Thread.sleep(slowDelayMillis);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
        writeJson(exchange, 503, null, Map.of(
            "error", Map.of("message", "upstream-slow-outage", "type", "server_error")));
      }
      case IO_FAILURE -> exchange.close();
    }
  }

  private static void writeJson(HttpExchange exchange, int status, String retryAfter, Object body)
      throws IOException {
    byte[] bytes = JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    if (retryAfter != null) {
      exchange.getResponseHeaders().set("Retry-After", retryAfter);
    }
    exchange.sendResponseHeaders(status, bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }

  private static boolean isIoCause(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
      if (cause instanceof com.openai.errors.OpenAIIoException || cause instanceof IOException) {
        return true;
      }
    }
    return false;
  }

  private static double timerCount(MeterRegistry meters, String name, String operation) {
    var timer = meters.find(name).tag("operation", operation).timer();
    return timer == null ? 0 : timer.count();
  }

  private static double counterCount(MeterRegistry meters, String name, String operation) {
    var counter = meters.find(name).tag("operation", operation).counter();
    return counter == null ? 0 : counter.count();
  }

  @Override
  public void close() {
    transport.close();
    server.stop(0);
  }
}
