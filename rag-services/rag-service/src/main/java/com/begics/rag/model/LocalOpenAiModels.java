package com.begics.rag.model;

import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
@ConditionalOnProperty(name = "rag.provider", havingValue = "local")
public class LocalOpenAiModels {
  @Bean
  LocalOpenAiProperties localOpenAiProperties(Environment environment) {
    String chatUrl = required(environment, "rag.local.chat-base-url", "RAG_LOCAL_CHAT_BASE_URL");
    String embeddingUrl = required(environment, "rag.local.embedding-base-url", "RAG_LOCAL_EMBEDDING_BASE_URL");
    String chatModel = required(environment, "rag.local.chat-model", "RAG_LOCAL_CHAT_MODEL");
    String embeddingModel = required(environment, "rag.local.embedding-model", "RAG_LOCAL_EMBEDDING_MODEL");
    int timeoutMs = environment.getProperty("rag.local.request-timeout-ms", Integer.class, 60_000);
    int maxRetries = environment.getProperty("rag.local.max-retries", Integer.class, 0);
    int maxCompletionTokens = environment.getProperty(
        "rag.guardrails.max-completion-tokens", Integer.class, 512);
    if (timeoutMs < 1 || timeoutMs > 300_000) {
      throw new IllegalStateException("RAG_LOCAL_REQUEST_TIMEOUT_MS must be between 1 and 300000");
    }
    if (maxRetries < 0 || maxRetries > 2) {
      throw new IllegalStateException("RAG_LOCAL_MAX_RETRIES must be between 0 and 2");
    }
    if (maxCompletionTokens < 1 || maxCompletionTokens > 8192) {
      throw new IllegalStateException("RAG_GUARDRAILS_MAX_COMPLETION_TOKENS must be between 1 and 8192");
    }
    return new LocalOpenAiProperties(
        localBaseUrl(chatUrl, "RAG_LOCAL_CHAT_BASE_URL", false),
        environment.getProperty("rag.local.chat-api-key", "local"),
        chatModel,
        localBaseUrl(embeddingUrl, "RAG_LOCAL_EMBEDDING_BASE_URL", false),
        environment.getProperty("rag.local.embedding-api-key", "local"),
        embeddingModel,
        EmbeddingDimensions.configured(environment),
        Duration.ofMillis(timeoutMs), maxRetries, maxCompletionTokens);
  }

  @Bean
  ProviderTextRedactor localProviderTextRedactor() {
    return new ProviderTextRedactor();
  }

  @Bean
  ProviderCallLimiter localProviderCallLimiter(
      ObjectProvider<MeterRegistry> meterRegistry, Environment environment) {
    int maxConcurrentCalls = environment.getProperty(
        "rag.provider-limits.max-concurrent-calls", Integer.class, 20);
    return new ProviderCallLimiter(meterRegistry.getIfAvailable(SimpleMeterRegistry::new), maxConcurrentCalls);
  }

  @Bean(destroyMethod = "close")
  LocalOpenAiTransports localOpenAiTransports(LocalOpenAiProperties properties) {
    return new LocalOpenAiTransports(
        new InfomaniakSdkTransport(properties.chatBaseUrl(), properties.chatApiKey(),
            properties.requestTimeout(), properties.maxRetries(), new LocalOpenAiHttpClient(properties.requestTimeout())),
        new InfomaniakSdkTransport(properties.embeddingBaseUrl(), properties.embeddingApiKey(),
            properties.requestTimeout(), properties.maxRetries(), new LocalOpenAiHttpClient(properties.requestTimeout())));
  }

  @Bean
  EmbeddingModel localEmbeddingModel(
      LocalOpenAiProperties properties, LocalOpenAiTransports transports, ProviderTextRedactor redactor,
      ProviderCallLimiter limiter, ObjectProvider<TraceOperations> tracingProvider, ProviderUsageRecorder recorder) {
    TraceOperations tracing = tracingProvider.getIfAvailable(TraceOperations::noop);
    return new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        return embedAll(List.of(text)).getFirst();
      }

      @Override
      public String modelId() {
        return properties.embeddingModel();
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        if (texts.isEmpty()) return List.of();
        List<String> safeTexts = texts.stream().map(redactor::redact).toList();
        return limiter.call(ProviderCallLimiter.Operation.EMBEDDING,
            () -> ProviderUsageCall.execute(recorder, tracing, "embeddings", properties.embeddingModel(),
                false, call -> {
              call.trackHttpClientInvocations();
              var response = transports.embedding().embeddings(
                  embeddingOptions(properties), call, properties.requestTimeout())
                  .embedForResponse(safeTexts);
              Usage usage = response.getMetadata().getUsage();
              if (usage != null && !(usage instanceof org.springframework.ai.chat.metadata.EmptyUsage)) {
                call.input(usage.getPromptTokens());
              }
              if (response.getResults() == null || response.getResults().size() != texts.size()) {
                throw new IllegalStateException("Local embedding provider returned an unexpected number of vectors");
              }
              float[][] ordered = new float[texts.size()][];
              for (var result : response.getResults()) {
                Integer index = result.getIndex();
                if (index == null || index < 0 || index >= ordered.length || ordered[index] != null) {
                  throw new IllegalStateException("Local embedding provider returned an invalid or duplicate index");
                }
                ordered[index] = InfomaniakAiModels.validateEmbeddingDimensions(
                    result.getOutput(), properties.embeddingDimensions());
              }
              return List.copyOf(Arrays.asList(ordered));
            }));
      }
    };
  }

  @Bean
  StructuredChatModel localChatModel(
      LocalOpenAiProperties properties, LocalOpenAiTransports transports, ProviderTextRedactor redactor,
      ProviderCallLimiter limiter, ObjectProvider<TraceOperations> tracingProvider, ProviderUsageRecorder recorder) {
    TraceOperations tracing = tracingProvider.getIfAvailable(TraceOperations::noop);
    return new StructuredChatModel() {
      @Override
      public String modelId() {
        return properties.chatModel();
      }

      @Override
      public String answer(String question, String context) {
        String answer = limiter.call(ProviderCallLimiter.Operation.CHAT,
            () -> ProviderUsageCall.execute(recorder, tracing, "chat", properties.chatModel(), false, call -> {
              call.trackHttpClientInvocations();
              ChatResponse response = transports.chat().chat(chatOptions(properties), call, properties.requestTimeout())
                  .call(InfomaniakAiModels.groundedAnswerPrompt(
                      redactor.redact(question), redactor.redact(context)));
              call.chat(response.getMetadata().getUsage());
              return outputText(response);
            }));
        return redactor.redact(answer);
      }


      @Override
      public String answerWithSchema(String instructions, String context, String jsonSchema) {
        var prompt = new org.springframework.ai.chat.prompt.Prompt(
            List.of(new org.springframework.ai.chat.messages.SystemMessage(redactor.redact(instructions)),
                new org.springframework.ai.chat.messages.UserMessage(redactor.redact(context))),
            structuredChatOptions(properties, jsonSchema));
        String output = limiter.call(ProviderCallLimiter.Operation.STRUCTURED_CHAT,
            () -> ProviderUsageCall.execute(recorder, tracing, "chat", properties.chatModel(), false, call -> {
              call.trackHttpClientInvocations();
              ChatResponse response = transports.chat().chat(chatOptions(properties), call, properties.requestTimeout()).call(prompt);
              call.chat(response.getMetadata().getUsage());
              return outputText(response);
            }));
        return redactor.redact(output);
      }
    };
  }

  static OpenAiChatOptions chatOptions(LocalOpenAiProperties properties) {
    return OpenAiChatOptions.builder()
        .model(properties.chatModel())
        .baseUrl(properties.chatBaseUrl())
        .apiKey(properties.chatApiKey())
        .maxCompletionTokens(properties.maxCompletionTokens())
        .timeout(properties.requestTimeout())
        .maxRetries(properties.maxRetries())
        .build();
  }

  static OpenAiEmbeddingOptions embeddingOptions(LocalOpenAiProperties properties) {
    return OpenAiEmbeddingOptions.builder()
        .model(properties.embeddingModel())
        .baseUrl(properties.embeddingBaseUrl())
        .apiKey(properties.embeddingApiKey())
        .timeout(properties.requestTimeout())
        .maxRetries(properties.maxRetries())
        .build();
  }

  private static OpenAiChatOptions structuredChatOptions(LocalOpenAiProperties properties, String schema) {
    return OpenAiChatOptions.builder()
        .model(properties.chatModel())
        .baseUrl(properties.chatBaseUrl())
        .apiKey(properties.chatApiKey())
        .maxCompletionTokens(properties.maxCompletionTokens())
        .outputSchema(schema)
        .timeout(properties.requestTimeout())
        .maxRetries(properties.maxRetries())
        .build();
  }

  private static String outputText(ChatResponse response) {
    if (response == null || response.getResult() == null || response.getResult().getOutput() == null
        || response.getResult().getOutput().getText() == null) {
      throw new IllegalStateException("Local chat provider returned no answer text");
    }
    return response.getResult().getOutput().getText();
  }

  private static String required(Environment environment, String key, String setting) {
    String value = environment.getProperty(key);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(setting + " is required when RAG_PROVIDER=local");
    }
    return value.strip();
  }

  /** Accepts loopback only, plus Docker Desktop's name for the host when the service itself runs in a container. */
  static String localBaseUrl(String value, String setting, boolean allowContainerHost) {
    try {
      URI uri = URI.create(value);
      String host = uri.getHost();
      boolean loopback = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
          || "::1".equals(host) || "[::1]".equals(host)
          || (allowContainerHost && "host.docker.internal".equalsIgnoreCase(host));
      if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
          || !loopback || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
          || (uri.getPort() == 0 || uri.getPort() > 65_535)) {
        throw new IllegalArgumentException();
      }
      return uri.toString().replaceAll("/+$", "");
    } catch (IllegalArgumentException exception) {
      throw new IllegalStateException(setting + " must be an HTTP(S) loopback"
          + (allowContainerHost ? " or host.docker.internal" : "") + " base URL without credentials or query",
          exception);
    }
  }

  record LocalOpenAiProperties(
      String chatBaseUrl, String chatApiKey, String chatModel,
      String embeddingBaseUrl, String embeddingApiKey, String embeddingModel,
      int embeddingDimensions, Duration requestTimeout, int maxRetries, int maxCompletionTokens) {}

  record LocalOpenAiTransports(InfomaniakSdkTransport chat, InfomaniakSdkTransport embedding)
      implements AutoCloseable {
    @Override
    public void close() {
      chat.close();
      embedding.close();
    }
  }
}