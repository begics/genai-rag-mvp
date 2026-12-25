package com.begics.rag.model;

import java.time.Duration;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.core.env.Environment;

/**
 * An optional OpenAI-compatible server on the host that takes over the chat model's work (answers, grounding check,
 * evidence grading) while {@code rag.provider=infomaniak} keeps embeddings, reranking and planning. Meant for
 * comparing answer models on an unchanged search, not for production. Off when no address is set.
 */
record LocalAnswers(String baseUrl, String model, String apiKey, Duration timeout, InfomaniakSdkTransport transport)
    implements AutoCloseable {
  static final int MAX_TIMEOUT_MS = 300_000;

  static LocalAnswers from(Environment environment) {
    String url = environment.getProperty("rag.local-answers.base-url", "").strip();
    String model = environment.getProperty("rag.local-answers.model", "").strip();
    if (url.isEmpty() && model.isEmpty()) {
      return new LocalAnswers(null, null, null, null, null);
    }
    if (url.isEmpty() || model.isEmpty()) {
      throw new IllegalStateException("Set both RAG_LOCAL_ANSWERS_BASE_URL and RAG_LOCAL_ANSWERS_MODEL, or neither");
    }
    int timeoutMs = environment.getProperty("rag.local-answers.request-timeout-ms", Integer.class, MAX_TIMEOUT_MS);
    if (timeoutMs < 1 || timeoutMs > MAX_TIMEOUT_MS) {
      throw new IllegalStateException("RAG_LOCAL_ANSWERS_REQUEST_TIMEOUT_MS must be between 1 and " + MAX_TIMEOUT_MS);
    }
    String baseUrl = LocalOpenAiModels.localBaseUrl(url, "RAG_LOCAL_ANSWERS_BASE_URL", true);
    String apiKey = environment.getProperty("rag.local-answers.api-key", "local");
    Duration timeout = Duration.ofMillis(timeoutMs);
    return new LocalAnswers(baseUrl, model, apiKey, timeout,
        new InfomaniakSdkTransport(baseUrl, apiKey, timeout, 0, new LocalOpenAiHttpClient(timeout)));
  }

  boolean enabled() {
    return transport != null;
  }

  OpenAiChatOptions chatOptions(int maxCompletionTokens) {
    return OpenAiChatOptions.builder()
        .model(model)
        .maxCompletionTokens(maxCompletionTokens)
        .baseUrl(baseUrl)
        .apiKey(apiKey)
        .timeout(timeout)
        .maxRetries(0)
        .build();
  }

  @Override
  public void close() {
    if (transport != null) transport.close();
  }
}
