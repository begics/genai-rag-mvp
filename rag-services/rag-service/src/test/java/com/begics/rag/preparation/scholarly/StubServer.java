package com.begics.rag.preparation.scholarly;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** A local HTTP server for the import tests; records every request it receives. */
final class StubServer implements AutoCloseable {
  @FunctionalInterface
  interface Handler {
    void handle(HttpExchange exchange) throws IOException;
  }

  final List<URI> requests = new CopyOnWriteArrayList<>();
  final List<String> userAgents = new CopyOnWriteArrayList<>();
  private final HttpServer server;

  StubServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    server.start();
  }

  StubServer on(String path, Handler handler) {
    server.createContext(path, exchange -> {
      requests.add(exchange.getRequestURI());
      userAgents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
      try {
        handler.handle(exchange);
      } finally {
        exchange.close();
      }
    });
    return this;
  }

  URI uri(String path) {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
  }

  static void respond(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
    if (contentType != null) {
      exchange.getResponseHeaders().add("Content-Type", contentType);
    }
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(body);
      }
    }
  }

  static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
    respond(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8));
  }

  static void redirect(HttpExchange exchange, String location) throws IOException {
    exchange.getResponseHeaders().add("Location", location);
    exchange.sendResponseHeaders(302, -1);
  }

  /** A fetcher that may reach this server: plain HTTP and loopback are allowed only in tests. */
  static SafeHttpFetcher loopbackFetcher(Duration readTimeout, Duration totalTimeout) {
    return new SafeHttpFetcher(address -> address.isLoopbackAddress(), false, Duration.ofSeconds(2), readTimeout,
        totalTimeout, "test-agent");
  }

  static SafeHttpFetcher loopbackFetcher() {
    return loopbackFetcher(Duration.ofSeconds(5), Duration.ofSeconds(10));
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
