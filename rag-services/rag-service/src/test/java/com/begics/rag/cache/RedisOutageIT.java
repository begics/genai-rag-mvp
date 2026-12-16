package com.begics.rag.cache;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the two-tier query cache against a real Redis, then stops Redis mid-test. The shared tier is
 * optional by design: losing it must cost only cache hits, never a failed query.
 */
class RedisOutageIT {
  private static final DockerImageName REDIS_IMAGE = DockerImageName.parse("redis:7-alpine");
  private static final int REDIS_PORT = 6379;

  @Test
  void keepsServingQueriesFromTheLocalTierAndTheModelAfterRedisGoesDown() {
    try (GenericContainer<?> redis = new GenericContainer<>(REDIS_IMAGE).withExposedPorts(REDIS_PORT)) {
      redis.start();
      LettuceConnectionFactory connections = connectTo(redis);
      try {
        var template = new StringRedisTemplate(connections);
        SimpleMeterRegistry firstMeters = new SimpleMeterRegistry();
        RagQueryCache first = cache(firstMeters, template);
        RagQueryCache second = cache(new SimpleMeterRegistry(), template);
        AtomicInteger modelCalls = new AtomicInteger();

        first.embedding("model", "cached question", () -> {
          modelCalls.incrementAndGet();
          return new float[] {1, 2};
        });
        // A second instance finds the vector in Redis, so the shared tier is really in use.
        assertThat(second.embedding("model", "cached question", () -> {
          modelCalls.incrementAndGet();
          return new float[] {9};
        })).containsExactly(1, 2);
        assertThat(modelCalls).hasValue(1);

        redis.stop();

        assertThat(first.embedding("model", "cached question", () -> new float[] {9}))
            .as("entries already in the local tier keep being served")
            .containsExactly(1, 2);
        assertThat(first.embedding("model", "new question", () -> new float[] {3}))
            .as("a miss falls through to the model instead of failing")
            .containsExactly(3);
        assertThat(sharedErrors(firstMeters)).isPositive();
      } finally {
        connections.destroy();
      }
    }
  }

  private static LettuceConnectionFactory connectTo(GenericContainer<?> redis) {
    var connections = new LettuceConnectionFactory(
        new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(REDIS_PORT)),
        LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build());
    connections.afterPropertiesSet();
    connections.start();
    return connections;
  }

  private static RagQueryCache cache(MeterRegistry meters, StringRedisTemplate template) {
    return new RagQueryCache(10, Duration.ofMinutes(5), meters, template, new ObjectMapper());
  }

  private static double sharedErrors(MeterRegistry meters) {
    return meters.get("rag.cache.errors").tag("cache", "embedding").tag("tier", "shared").counter().count();
  }
}
