package com.begics.adkrag;

import com.google.adk.models.BaseLlm;
import com.google.adk.models.springai.SpringAI;
import com.openai.client.OpenAIClientAsyncImpl;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import java.time.Duration;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;

final class InfomaniakAdkModel {
  private static final String API_BASE_URL = "https://api.infomaniak.com/2/ai/";
  private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(60);
  private static final int DEFAULT_MAX_RETRIES = 1;

  private InfomaniakAdkModel() {}

  static BaseLlm fromEnvironment() {
    String model = optionalEnvironment("INFOMANIAK_AI_AGENT_PLANNER_MODEL");
    if (model == null) {
      model = requiredEnvironment("INFOMANIAK_AI_CHAT_MODEL");
    }
    return create(
        requiredEnvironment("INFOMANIAK_AI_API_KEY"),
        requiredEnvironment("INFOMANIAK_AI_PRODUCT_ID"),
        model,
        Duration.ofMillis(integerEnvironment("INFOMANIAK_AI_REQUEST_TIMEOUT_MS", 60_000)),
        maxRetriesFromEnvironment());
  }

  static BaseLlm create(String apiKey, String productId, String model) {
    return create(apiKey, productId, model, DEFAULT_REQUEST_TIMEOUT, DEFAULT_MAX_RETRIES);
  }

  static BaseLlm create(String apiKey, String productId, String model, Duration requestTimeout, int maxRetries) {
    if (apiKey == null || apiKey.isBlank()) {
      throw new IllegalArgumentException("INFOMANIAK_AI_API_KEY must be configured");
    }
    if (model == null || model.isBlank()) {
      throw new IllegalArgumentException("An Infomaniak chat model must be configured");
    }
    if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
      throw new IllegalArgumentException("INFOMANIAK_AI_REQUEST_TIMEOUT_MS must be positive");
    }
    if (maxRetries < 0 || maxRetries > 5) {
      throw new IllegalArgumentException("INFOMANIAK_AI_MAX_RETRIES must be between 0 and 5");
    }

    int parsedProductId;
    try {
      parsedProductId = Integer.parseInt(productId);
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("INFOMANIAK_AI_PRODUCT_ID must be a positive integer", exception);
    }
    if (parsedProductId <= 0) {
      throw new IllegalArgumentException("INFOMANIAK_AI_PRODUCT_ID must be a positive integer");
    }

    String modelName = model.strip();
    var transport = SpringAiOpenAiHttpClient.builder()
        .timeout(requestTimeout)
        .build();
    ClientOptions clientOptions = ClientOptions.builder()
        .baseUrl(API_BASE_URL + parsedProductId + "/openai/v1")
        .apiKey(apiKey.strip())
        .httpClient(transport)
        .maxRetries(maxRetries)
        .build();
    OpenAiChatModel chatModel = OpenAiChatModel.builder()
        .options(OpenAiChatOptions.builder().model(modelName).build())
        .openAiClient(new OpenAIClientImpl(clientOptions))
        .openAiClientAsync(new OpenAIClientAsyncImpl(clientOptions))
        .build();
    return new SpringAI(chatModel, modelName);
  }

  private static String requiredEnvironment(String name) {
    String value = optionalEnvironment(name);
    if (value == null) {
      throw new IllegalStateException("Missing required environment variable: " + name);
    }
    return value;
  }

  private static String optionalEnvironment(String name) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static int integerEnvironment(String name, int defaultValue) {
    String value = optionalEnvironment(name);
    if (value == null) {
      return defaultValue;
    }
    try {
      int parsed = Integer.parseInt(value);
      if (parsed < 1) {
        throw new IllegalStateException(name + " must be positive");
      }
      return parsed;
    } catch (NumberFormatException exception) {
      throw new IllegalStateException(name + " must be a positive integer", exception);
    }
  }

  private static int maxRetriesFromEnvironment() {
    String value = optionalEnvironment("INFOMANIAK_AI_MAX_RETRIES");
    if (value == null) {
      return DEFAULT_MAX_RETRIES;
    }
    try {
      int parsed = Integer.parseInt(value);
      if (parsed < 0 || parsed > 5) {
        throw new IllegalStateException("INFOMANIAK_AI_MAX_RETRIES must be between 0 and 5");
      }
      return parsed;
    } catch (NumberFormatException exception) {
      throw new IllegalStateException("INFOMANIAK_AI_MAX_RETRIES must be an integer", exception);
    }
  }
}