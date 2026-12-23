package com.begics.rag.retrieval;

import com.begics.rag.ablation.AblationSettings;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * Configures the optional local difficulty router. Disabled by default so existing requests stay on
 * {@link AnswerPreset#BALANCED} unless a preset is explicitly requested.
 */
@Configuration
public class DifficultyRouterConfiguration {
  @Bean
  DifficultyRouter difficultyRouter(
      @Value("${rag.router.enabled:false}") boolean configuredEnabled,
      @Value("${rag.router.mode:heuristic}") String mode,
      @Value("${rag.router.endpoint:}") String endpoint,
      @Value("${rag.router.timeout-ms:1500}") long timeoutMs,
      @Value("${rag.router.min-confidence:0.55}") double minConfidence,
      ObjectProvider<MeterRegistry> meterRegistry,
      ObjectMapper objectMapper,
      AblationSettings ablation) {
    // An evaluation ablation decides routing for its arms (only side arm D routes); otherwise the setting does.
    boolean enabled = ablation.difficultyRouting(configuredEnabled);
    HeuristicDifficultyClassifier heuristic = new HeuristicDifficultyClassifier();
    DifficultyClassifier primary = heuristic;
    DifficultyClassifier fallback = null;
    if (enabled && "http".equals(mode.strip().toLowerCase(Locale.ROOT))) {
      if (endpoint == null || endpoint.isBlank()) {
        throw new IllegalStateException("RAG_ROUTER_ENDPOINT must be set when RAG_ROUTER_MODE=http");
      }
      primary = new HttpDifficultyClassifier(URI.create(endpoint.strip()), Duration.ofMillis(timeoutMs), objectMapper);
      fallback = heuristic;
    } else if (enabled && !"heuristic".equals(mode.strip().toLowerCase(Locale.ROOT))) {
      throw new IllegalStateException("Unknown RAG_ROUTER_MODE: use heuristic or http");
    }
    return new DifficultyRouter(enabled, primary, fallback, minConfidence, meterRegistry.getIfAvailable());
  }
}
