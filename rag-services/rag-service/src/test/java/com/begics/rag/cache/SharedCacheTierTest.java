package com.begics.rag.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class SharedCacheTierTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);
  private final AtomicLong now = new AtomicLong();
  private final AtomicInteger errors = new AtomicInteger();
  private final SharedCacheTier tier = new SharedCacheTier(redis, now::get);

  @BeforeEach
  void redisIsDown() {
    when(redis.opsForValue()).thenReturn(values);
    when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));
  }

  private java.util.Optional<String> read() {
    return tier.read("answer", "key", value -> value, errors::incrementAndGet);
  }

  @Test
  void afterRepeatedFailuresReadsAndWritesSkipRedisUntilOneTrialSucceeds() {
    for (int i = 0; i < 10; i++) {
      assertThat(read()).isEmpty();
    }
    tier.write("answer", "key", Duration.ofMinutes(1), () -> "value", errors::incrementAndGet);
    verify(values, times(SharedCacheTier.FAILURES_BEFORE_PAUSE)).get(anyString());
    verify(values, times(0)).set(anyString(), anyString(), any(Duration.class));
    assertThat(errors).hasValue(SharedCacheTier.FAILURES_BEFORE_PAUSE);

    // Still down: one trial, then the next pause.
    now.addAndGet(SharedCacheTier.PAUSE.toNanos());
    read();
    read();
    verify(values, times(SharedCacheTier.FAILURES_BEFORE_PAUSE + 1)).get(anyString());

    now.addAndGet(SharedCacheTier.PAUSE.toNanos());
    org.mockito.Mockito.doReturn("value").when(values).get(anyString());
    assertThat(read()).contains("value");
    assertThat(read()).contains("value");
  }

  @Test
  void singleFailuresBetweenSuccessesNeverPause() {
    for (int i = 0; i < 6; i++) {
      org.mockito.Mockito.doThrow(new RedisConnectionFailureException("down")).when(values).get(anyString());
      read();
      org.mockito.Mockito.doReturn("value").when(values).get(anyString());
      assertThat(read()).contains("value");
    }
  }

  /** Erasing a workspace must reach Redis as soon as it can. */
  @Test
  void deletesAreTriedEvenWhilePaused() {
    for (int i = 0; i < 5; i++) {
      read();
    }
    tier.deleteByPrefix("answer", "workspace", errors::incrementAndGet);
    verify(redis).executeWithStickyConnection(any());
  }
}
