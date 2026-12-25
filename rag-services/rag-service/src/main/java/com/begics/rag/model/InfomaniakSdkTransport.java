package com.begics.rag.model;

import com.openai.client.OpenAIClientAsyncImpl;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.openai.core.RequestOptions;
import com.openai.core.http.HttpClient;
import com.openai.core.http.HttpRequest;
import com.openai.core.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;

final class InfomaniakSdkTransport implements AutoCloseable {
  private final HttpClient transport;
  private final ClientOptions options;

  InfomaniakSdkTransport(String baseUrl, String apiKey, Duration timeout, int maxRetries) {
    this(baseUrl, apiKey, timeout, maxRetries, SpringAiOpenAiHttpClient.builder().timeout(timeout).build());
  }

  InfomaniakSdkTransport(String baseUrl, String apiKey, Duration timeout, int maxRetries, HttpClient transport) {
    this.transport = transport;
    options = ClientOptions.builder().httpClient(transport).baseUrl(baseUrl).apiKey(apiKey)
        .timeout(timeout).maxRetries(maxRetries).putHeader("User-Agent", "spring-ai-openai").build();
  }

  /** {@code timeout}: the limit for each attempt of this call. */
  OpenAiChatModel chat(OpenAiChatOptions modelOptions, ProviderUsageCall call, Duration timeout) {
    ClientOptions tracked = trackedOptions(call, timeout);
    return OpenAiChatModel.builder().options(modelOptions)
        .openAiClient(new OpenAIClientImpl(tracked))
        .openAiClientAsync(new OpenAIClientAsyncImpl(tracked))
        .build();
  }

  OpenAiEmbeddingModel embeddings(OpenAiEmbeddingOptions modelOptions, ProviderUsageCall call, Duration timeout) {
    return OpenAiEmbeddingModel.builder().options(modelOptions)
        .openAiClient(new OpenAIClientImpl(trackedOptions(call, timeout))).build();
  }

  private ClientOptions trackedOptions(ProviderUsageCall call, Duration timeout) {
    return options.toBuilder().timeout(timeout).httpClient(new CountingClient(transport, call)).build();
  }

  @Override
  public void close() {
    options.close();
  }

  private record CountingClient(HttpClient delegate, ProviderUsageCall call) implements HttpClient {
    @Override
    public HttpResponse execute(HttpRequest request, RequestOptions options) {
      call.httpClientInvocation();
      return delegate.execute(request, options);
    }

    @Override
    public CompletableFuture<HttpResponse> executeAsync(HttpRequest request, RequestOptions options) {
      call.httpClientInvocation();
      return delegate.executeAsync(request, options);
    }

    @Override
    public void close() {
      // The application owns the shared transport.
    }
  }
}
