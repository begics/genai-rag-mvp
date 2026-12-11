package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class QualityAgentPropertiesTest {
  @Test
  void requiresTheSharedTokenAndProviderConfigurationWhenEnabled() {
    assertThatThrownBy(() -> properties(true, "", "test-key"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("INTERNAL_TOKEN");
    assertThatThrownBy(() -> new QualityAgentProperties(
        true, "secret", "http://rag-service:8080", 60000, 60000, "model", "key", "0"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new QualityAgentProperties(
        true, "secret", "https://example.org", 60000, 60000, "model", "key", "1234"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("RAG_API_BASE_URL");
  }

  @Test
  void disabledAgentCanStartWithoutProviderSecrets() {
    properties(false, "", "");
  }

  private static QualityAgentProperties properties(boolean enabled, String token, String apiKey) {
    return new QualityAgentProperties(enabled, token, "http://rag-service:8080", 60000, 60000,
        "model", apiKey, "1234");
  }
}