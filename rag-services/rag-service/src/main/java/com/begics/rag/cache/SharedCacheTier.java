package com.begics.rag.cache;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.JacksonException;

/**
 * Optional Redis tier shared by all instances. A failure or malformed entry counts as a miss: it is
 * reported through the caller's error counter and the local cache keeps working. After several failures in a row, reads
 * and writes skip Redis for a while, so an outage does not add its timeout to every query. Deletes are always tried.
 */
final class SharedCacheTier {
  private static final String KEY_PREFIX = "rag:query-cache:";
  private static final Logger log = LoggerFactory.getLogger(RagQueryCache.class);
  private final StringRedisTemplate redis;
  static final int FAILURES_BEFORE_PAUSE = 3;
  static final Duration PAUSE = Duration.ofSeconds(30);
  private final LongSupplier nanoTime;
  private final AtomicInteger failuresInARow = new AtomicInteger();
  private final AtomicLong lastFailure = new AtomicLong();

  SharedCacheTier(StringRedisTemplate redis) {
    this(redis, System::nanoTime);
  }

  SharedCacheTier(StringRedisTemplate redis, LongSupplier nanoTime) {
    this.redis = redis;
    this.nanoTime = nanoTime;
  }

  /** While paused, one caller per pause tries Redis again; the others go on without it. */
  private boolean paused() {
    if (failuresInARow.get() < FAILURES_BEFORE_PAUSE) {
      return false;
    }
    long last = lastFailure.get();
    long now = nanoTime.getAsLong();
    return now - last < PAUSE.toNanos() || !lastFailure.compareAndSet(last, now);
  }

  <T> Optional<T> read(String cacheName, String key, ValueReader<T> reader, Runnable recordError) {
    if (redis == null || paused()) {
      return Optional.empty();
    }
    try {
      String value = redis.opsForValue().get(redisKey(cacheName, key));
      failuresInARow.set(0);
      if (value == null) {
        return Optional.empty();
      }
      try {
        return Optional.of(reader.read(value));
      } catch (JacksonException | IllegalArgumentException exception) {
        recordError.run();
        log.warn("Ignoring malformed shared RAG cache entry for cache={}", cacheName);
        redis.delete(redisKey(cacheName, key));
        return Optional.empty();
      }
    } catch (DataAccessException exception) {
      recordFailure(recordError, "read");
      return Optional.empty();
    }
  }

  void write(String cacheName, String key, Duration ttl, ValueWriter writer, Runnable recordError) {
    if (redis == null || paused()) {
      return;
    }
    try {
      redis.opsForValue().set(redisKey(cacheName, key), writer.write(), ttl);
      failuresInARow.set(0);
    } catch (JacksonException exception) {
      recordError.run();
      log.warn("Could not serialize shared RAG cache entry for cache={}", cacheName);
    } catch (DataAccessException exception) {
      recordFailure(recordError, "write");
    }
  }

  void deleteByPrefix(String cacheName, String prefix, Runnable recordError) {
    if (redis == null) {
      return;
    }
    String pattern = redisKey(cacheName, prefix) + "*";
    ScanOptions options = ScanOptions.scanOptions().match(pattern).count(100).build();
    try (Cursor<byte[]> cursor = redis.executeWithStickyConnection(
        connection -> connection.keyCommands().scan(options))) {
      if (cursor == null) {
        return;
      }
      while (cursor.hasNext()) {
        redis.delete(new String(cursor.next(), StandardCharsets.UTF_8));
      }
    } catch (DataAccessException exception) {
      recordFailure(recordError, "delete");
    }
  }

  private void recordFailure(Runnable recordError, String operation) {
    recordError.run();
    lastFailure.set(nanoTime.getAsLong());
    if (failuresInARow.incrementAndGet() == FAILURES_BEFORE_PAUSE) {
      log.warn("Shared RAG cache failed {} times in a row; trying it again every {} s",
          FAILURES_BEFORE_PAUSE, PAUSE.toSeconds());
    }
    log.warn("Shared RAG cache unavailable during {}; continuing with the local cache", operation);
  }

  private static String redisKey(String cacheName, String key) {
    return KEY_PREFIX + cacheName + ":" + key;
  }

  @FunctionalInterface
  interface ValueReader<T> {
    T read(String value) throws JacksonException;
  }

  @FunctionalInterface
  interface ValueWriter {
    String write() throws JacksonException;
  }
}
