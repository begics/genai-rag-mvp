package com.begics.rag.model;

import com.openai.core.RequestOptions;
import com.openai.core.http.Headers;
import com.openai.core.http.HttpClient;
import com.openai.core.http.HttpRequest;
import com.openai.core.http.HttpResponse;
import com.openai.errors.OpenAIIoException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

final class LocalOpenAiHttpClient implements HttpClient {
  private final java.net.http.HttpClient client;
  private final Duration timeout;

  LocalOpenAiHttpClient(Duration timeout) {
    this.timeout = timeout;
    client = java.net.http.HttpClient.newBuilder()
        .connectTimeout(timeout)
        .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
        .proxy(ProxySelector.of(null))
        .build();
  }

  @Override
  public HttpResponse execute(HttpRequest request, RequestOptions options) {
    try {
      return adapt(client.send(adapt(request), BodyHandlers.ofByteArray()));
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new OpenAIIoException("Local model request interrupted", failure);
    } catch (IOException failure) {
      throw new OpenAIIoException("Local model request failed", failure);
    }
  }

  @Override
  public CompletableFuture<HttpResponse> executeAsync(HttpRequest request, RequestOptions options) {
    return client.sendAsync(adapt(request), BodyHandlers.ofByteArray()).thenApply(LocalOpenAiHttpClient::adapt);
  }

  @Override
  public void close() {
    client.close();
  }

  private java.net.http.HttpRequest adapt(HttpRequest request) {
    var builder = java.net.http.HttpRequest.newBuilder(URI.create(request.url())).timeout(timeout);
    request.headers().asMap().forEach((name, values) -> values.forEach(value -> builder.header(name, value)));
    var body = request.body();
    if (body == null) {
      return builder.method(request.method().name(), BodyPublishers.noBody()).build();
    }
    try (body) {
      var bytes = new ByteArrayOutputStream();
      body.writeTo(bytes);
      return builder.setHeader("Content-Type", body.contentType())
          .method(request.method().name(), BodyPublishers.ofByteArray(bytes.toByteArray())).build();
    }
  }

  private static HttpResponse adapt(java.net.http.HttpResponse<byte[]> response) {
    return new BufferedResponse(response.statusCode(), Headers.builder().putAll(response.headers().map()).build(),
        new ByteArrayInputStream(response.body()));
  }

  private record BufferedResponse(int statusCode, Headers headers, InputStream body) implements HttpResponse {
    @Override
    public void close() {}
  }
}