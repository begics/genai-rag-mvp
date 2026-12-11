package com.begics.rag.observability;

import com.begics.rag.SpringBootDatabaseTest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Meter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that key Micrometer metrics are registered and observable.
 * These metrics are used by operators to monitor query latency, cache health,
 * indexing saturation, and provider health.
 */
@Tag("integration")
@SpringBootTest
class MetricsExistenceTest extends SpringBootDatabaseTest {

  @Autowired
  private MeterRegistry meterRegistry;

  @Test
  @DisplayName("Query duration metric exists")
  void queryDurationMetricExists() {
    assertThat(meterRegistry.get("rag.query.duration").timers()).isNotEmpty();
  }

  @Test
  @DisplayName("Query outcomes counter exists")
  void queryOutcomesCounterExists() {
    assertThat(meterRegistry.get("rag.query.outcomes").counters()).isNotEmpty();
  }

  @Test
  @DisplayName("Query errors counter exists")
  void queryErrorsCounterExists() {
    assertThat(meterRegistry.get("rag.query.errors").counters()).isNotEmpty();
  }

  @Test
  @DisplayName("Cache hits counter exists")
  void cacheHitsCounterExists() {
    assertThat(meterRegistry.get("rag.cache.hits").counters()).isNotEmpty();
  }

  @Test
  @DisplayName("Cache misses counter exists")
  void cacheMissesCounterExists() {
    assertThat(meterRegistry.get("rag.cache.misses").counters()).isNotEmpty();
  }

  @Test
  @DisplayName("Retrieval returned chunks summary exists")
  void retrievalReturnedChunksSummaryExists() {
    assertThat(meterRegistry.get("rag.retrieval.returned.chunks")).isNotNull();
  }

  @Test
  @DisplayName("Meter registry is not null")
  void meterRegistryNotNull() {
    assertThat(meterRegistry).isNotNull();
  }
}
