package com.begics.rag.model;

import com.begics.rag.generation.GroundingVerifier;
import com.begics.rag.generation.ChatModel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
public class DeterministicModels {
  @Bean
  @ConditionalOnProperty(name = "rag.provider", havingValue = "offline", matchIfMissing = true)
  EmbeddingModel embeddingModel(Environment environment) {
    int dimensions = EmbeddingDimensions.configured(environment);
    return text -> {
      float[] result = new float[dimensions];
      byte[] digest;
      try {
        digest = MessageDigest.getInstance("SHA-256").digest(text.toLowerCase().getBytes(StandardCharsets.UTF_8));
      } catch (NoSuchAlgorithmException exception) {
        throw new IllegalStateException(exception);
      }
      for (int i = 0; i < result.length; i++) {
        result[i] = (digest[i % digest.length] & 0xff) / 255.0f;
      }
      return result;
    };
  }

  @Bean
  @ConditionalOnProperty(name = "rag.provider", havingValue = "offline", matchIfMissing = true)
  ChatModel chatModel() {
    return new ChatModel() {
      @Override
      public String modelId() {
        return "offline-deterministic";
      }

      @Override
      public String answer(String question, String context) {
        return context.isBlank()
            ? "I could not find an answer in the indexed sources."
            : "Based on the indexed sources: " + context.lines().findFirst().orElse(context);
      }
    };
  }

  @Bean
  @ConditionalOnProperty(name = "rag.provider", havingValue = "offline", matchIfMissing = true)
  GroundingVerifier groundingVerifier() {
    String prefix = "Based on the indexed sources: ";
    return new GroundingVerifier() {
      @Override
      public String modelId() {
        return "offline-deterministic";
      }

      @Override
      public boolean isGrounded(String question, String answer, String context) {
        return answer != null && answer.startsWith(prefix)
            && context.contains(answer.substring(prefix.length()).strip());
      }
    };
  }

  @Bean
  @ConditionalOnOfflineSupport
  Reranker reranker() {
    return (query, candidates, limit) -> candidates.stream().limit(limit).toList();
  }
}
