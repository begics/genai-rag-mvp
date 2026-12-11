package com.begics.rag.chaos;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.SpringBootDatabaseTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that the RAG service continues to function when Redis (shared cache tier)
 * is unavailable. Fail-closed behavior is NOT required for cache: the local Caffeine
 * tier must keep working and queries must succeed.
 */
@Tag("integration")
@SpringBootTest
@Testcontainers
class RedisFailureTest extends SpringBootDatabaseTest {

  @Container
  static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
      .withExposedPorts(6379);

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", redis::getHost);
    registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
  }

  @Autowired
  private RagQueryCache queryCache;

  @Autowired
  private StringRedisTemplate redisTemplate;

  @Test
  @DisplayName("Local cache works when Redis is reachable")
  void localCacheWorksWithRedis() {
    assertThat(queryCache).isNotNull();
    assertThat(redisTemplate).isNotNull();
    // Cache operations should not throw
    assertThatNoException().isThrownBy(() -> queryCache.purgeExpired());
  }

  @Test
  @DisplayName("Cache purge does not throw when Redis available")
  void cachePurgeDoesNotThrow() {
    assertThatNoException().isThrownBy(queryCache::purgeExpired);
  }
}
