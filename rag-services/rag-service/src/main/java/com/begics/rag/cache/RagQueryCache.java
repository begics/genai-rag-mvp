package com.begics.rag.cache;

import com.begics.rag.contract.ApiModels;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
public final class RagQueryCache {
  private static final int DEFAULT_MAX_ENTRIES = 1_000;
  private static final int DEFAULT_TTL_SECONDS = 300;
  private static final String REDIS_KEY_PREFIX = "rag:query-cache:";
  static final String BINARY_VECTOR_PREFIX = "b64:";
  private static final TypeReference<ApiModels.QueryResponse> QUERY_RESPONSE_TYPE = new TypeReference<>() {};
  private static final Logger log = LoggerFactory.getLogger(RagQueryCache.class);
  private final LocalCache<String, float[]> embeddings;
  private final LocalCache<String, ApiModels.QueryResponse> answers;
  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;
  private final Duration ttl;

  @Autowired
  public RagQueryCache(
      Environment environment, ObjectProvider<MeterRegistry> meterRegistry,
      StringRedisTemplate redis, ObjectMapper objectMapper) {
    this(
        environment.getProperty("rag.cache.max-entries", Integer.class, DEFAULT_MAX_ENTRIES),
        Duration.ofSeconds(environment.getProperty(
            "rag.cache.ttl-seconds", Integer.class, DEFAULT_TTL_SECONDS)),
        meterRegistry.getIfAvailable(SimpleMeterRegistry::new), redis, objectMapper);
  }

  public RagQueryCache(int maxEntries, Duration ttl, MeterRegistry meterRegistry) {
    this(maxEntries, ttl, meterRegistry, null, new ObjectMapper());
  }

  RagQueryCache(
      int maxEntries, Duration ttl, MeterRegistry meterRegistry,
      StringRedisTemplate redis, ObjectMapper objectMapper) {
    if (maxEntries < 1 || maxEntries > 10_000 || ttl == null || ttl.isNegative() || ttl.isZero()
        || ttl.compareTo(Duration.ofHours(1)) > 0 || meterRegistry == null || objectMapper == null) {
      throw new IllegalArgumentException("RAG cache limits must be positive and within their configured bounds");
    }
    this.embeddings = new LocalCache<>("embedding", maxEntries, ttl, meterRegistry);
    this.answers = new LocalCache<>("answer", maxEntries, ttl, meterRegistry);
    this.redis = redis;
    this.objectMapper = objectMapper;
    this.ttl = ttl;
  }

  public float[] embedding(String modelId, String text, Supplier<float[]> compute) {
    String key = fingerprint(modelId, text);
    Optional<float[]> cached = embeddings.get(key);
    if (cached.isPresent()) {
      return cached.get().clone();
    }
    Optional<float[]> shared = sharedGetEmbedding(key);
    if (shared.isPresent()) {
      embeddings.put(key, shared.get().clone());
      embeddings.recordSharedHit();
      return shared.get().clone();
    }
    embeddings.recordSharedMiss();
    float[] vector = Objects.requireNonNull(compute.get(), "Embedding model returned null");
    embeddings.put(key, vector.clone());
    sharedPutEmbedding(key, vector);
    return vector.clone();
  }

  public List<float[]> embeddings(
      String modelId, List<String> texts, Function<List<String>, List<float[]>> computeBatch) {
    if (texts.isEmpty()) {
      return List.of();
    }
    if (texts.size() == 1) {
      String text = texts.get(0);
      return List.of(embedding(modelId, text, () -> {
        List<float[]> computed = computeBatch.apply(List.of(text));
        if (computed == null || computed.size() != 1) {
          throw new IllegalStateException("Embedding model returned an unexpected number of vectors");
        }
        return computed.get(0);
      }));
    }
    float[][] results = new float[texts.size()][];
    Map<String, List<Integer>> missedByKey = new LinkedHashMap<>();
    List<String> missedTexts = new ArrayList<>();
    List<String> missedKeys = new ArrayList<>();
    for (int i = 0; i < texts.size(); i++) {
      String text = texts.get(i);
      String key = fingerprint(modelId, text);
      Optional<float[]> cached = embeddings.get(key);
      if (cached.isPresent()) {
        results[i] = cached.get().clone();
        continue;
      }
      Optional<float[]> shared = sharedGetEmbedding(key);
      if (shared.isPresent()) {
        embeddings.put(key, shared.get().clone());
        embeddings.recordSharedHit();
        results[i] = shared.get().clone();
        continue;
      }
      embeddings.recordSharedMiss();
      List<Integer> indices = missedByKey.computeIfAbsent(key, ignored -> {
        missedTexts.add(text);
        missedKeys.add(key);
        return new ArrayList<>();
      });
      indices.add(i);
    }
    if (!missedTexts.isEmpty()) {
      List<float[]> computed = Objects.requireNonNull(
          computeBatch.apply(List.copyOf(missedTexts)), "Embedding model returned null");
      if (computed.size() != missedTexts.size()) {
        throw new IllegalStateException("Embedding model returned an unexpected number of vectors");
      }
      for (int i = 0; i < missedKeys.size(); i++) {
        String key = missedKeys.get(i);
        float[] vector = Objects.requireNonNull(computed.get(i), "Embedding model returned null");
        embeddings.put(key, vector.clone());
        sharedPutEmbedding(key, vector);
        for (int targetIndex : missedByKey.get(key)) {
          results[targetIndex] = vector.clone();
        }
      }
    }
    return Arrays.asList(results);
  }

  public Optional<ApiModels.QueryResponse> answer(String key) {
    Optional<ApiModels.QueryResponse> cached = answers.get(key);
    if (cached.isPresent()) {
      return cached;
    }
    Optional<ApiModels.QueryResponse> shared = sharedGetAnswer(key);
    if (shared.isPresent()) {
      ApiModels.QueryResponse copy = copyResponse(shared.get());
      answers.put(key, copy);
      answers.recordSharedHit();
      return Optional.of(copy);
    }
    answers.recordSharedMiss();
    return Optional.empty();
  }

  public void cacheAnswer(String key, ApiModels.QueryResponse response) {
    ApiModels.QueryResponse copy = copyResponse(response);
    answers.put(key, copy);
    sharedPutAnswer(key, copy);
  }

  public void purgeExpired() {
    embeddings.cleanUp();
    answers.cleanUp();
  }

  public String answerKey(
      String workspaceId, String question, List<ApiModels.SourceReference> sources) {
    return answerKey(workspaceId, question, sources, "");
  }

  public String answerKey(
      String workspaceId, String question, List<ApiModels.SourceReference> sources, String context) {
    List<String> parts = new ArrayList<>(2 + sources.size() * 4);
    parts.add(workspaceId);
    parts.add(question);
    parts.add(context);
    for (ApiModels.SourceReference source : sources) {
      parts.add(source.documentId());
      parts.add(source.source());
      parts.add(Integer.toString(source.chunk()));
      parts.add(source.excerpt());
      parts.add(source.pageNumber() == null ? "" : source.pageNumber().toString());
    }
    return fingerprint(parts.toArray(String[]::new));
  }

  int embeddingEntries() {
    return embeddings.size();
  }

  int answerEntries() {
    return answers.size();
  }

  static String encodeVector(float[] vector) {
    ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.BIG_ENDIAN);
    for (float value : vector) {
      buffer.putFloat(value);
    }
    return BINARY_VECTOR_PREFIX + Base64.getEncoder().encodeToString(buffer.array());
  }

  float[] decodeVector(String value) throws JacksonException {
    if (value.startsWith(BINARY_VECTOR_PREFIX)) {
      byte[] bytes = Base64.getDecoder().decode(value.substring(BINARY_VECTOR_PREFIX.length()));
      if (bytes.length % Float.BYTES != 0) {
        throw new IllegalArgumentException("Malformed binary vector length");
      }
      ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
      float[] vector = new float[bytes.length / Float.BYTES];
      for (int i = 0; i < vector.length; i++) {
        vector[i] = buffer.getFloat();
      }
      return vector;
    }
    return objectMapper.readValue(value, float[].class);
  }

  private static String fingerprint(String... parts) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (String part : parts) {
        byte[] bytes = Objects.requireNonNull(part).getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private Optional<float[]> sharedGetEmbedding(String key) {
    if (redis == null) {
      return Optional.empty();
    }
    return readShared(embeddings, "embedding", key, this::decodeVector);
  }

  private Optional<ApiModels.QueryResponse> sharedGetAnswer(String key) {
    if (redis == null) {
      return Optional.empty();
    }
    return readShared(answers, "answer", key, value -> objectMapper.readValue(value, QUERY_RESPONSE_TYPE));
  }

  private <T> Optional<T> readShared(LocalCache<?, ?> cache, String cacheName, String key, ValueReader<T> reader) {
    try {
      String value = redis.opsForValue().get(redisKey(cacheName, key));
      if (value == null) {
        return Optional.empty();
      }
      try {
        return Optional.of(reader.read(value));
      } catch (JacksonException | IllegalArgumentException exception) {
        cache.recordSharedError();
        log.warn("Ignoring malformed shared RAG cache entry for cache={}", cacheName);
        redis.delete(redisKey(cacheName, key));
        return Optional.empty();
      }
    } catch (DataAccessException exception) {
      recordRedisFailure(cache, "read");
      return Optional.empty();
    }
  }

  private void sharedPutEmbedding(String key, float[] vector) {
    if (redis == null) {
      return;
    }
    try {
      redis.opsForValue().set(redisKey("embedding", key), encodeVector(vector), ttl);
    } catch (DataAccessException exception) {
      recordRedisFailure(embeddings, "write");
    }
  }

  private void sharedPutAnswer(String key, ApiModels.QueryResponse value) {
    if (redis == null) {
      return;
    }
    try {
      String json = objectMapper.writeValueAsString(value);
      redis.opsForValue().set(redisKey("answer", key), json, ttl);
    } catch (JacksonException exception) {
      answers.recordSharedError();
      log.warn("Could not serialize shared RAG cache entry for cache=answer");
    } catch (DataAccessException exception) {
      recordRedisFailure(answers, "write");
    }
  }

  private void recordRedisFailure(LocalCache<?, ?> cache, String operation) {
    cache.recordSharedError();
    log.warn("Shared RAG cache unavailable during {}; continuing with the local cache", operation);
  }

  private static String redisKey(String cacheName, String key) {
    return REDIS_KEY_PREFIX + cacheName + ":" + key;
  }

  private static ApiModels.QueryResponse copyResponse(ApiModels.QueryResponse response) {
    return new ApiModels.QueryResponse(
        response.answer(), List.copyOf(response.sources()), response.executionMetadata());
  }

  @FunctionalInterface
  private interface ValueReader<T> {
    T read(String value) throws JacksonException;
  }

  private static final class LocalCache<K, V> {
    private final Cache<K, V> cache;
    private final Counter localHits;
    private final Counter localMisses;
    private final Counter localEvictions;
    private final Counter sharedHits;
    private final Counter sharedMisses;
    private final Counter sharedErrors;

    LocalCache(String name, int maximumEntries, Duration ttl, MeterRegistry meters) {
      this.localHits = Counter.builder("rag.cache.hits")
          .tag("cache", name).tag("tier", "local").register(meters);
      this.localMisses = Counter.builder("rag.cache.misses")
          .tag("cache", name).tag("tier", "local").register(meters);
      this.localEvictions = Counter.builder("rag.cache.evictions")
          .tag("cache", name).tag("tier", "local").register(meters);
      this.sharedHits = Counter.builder("rag.cache.hits")
          .tag("cache", name).tag("tier", "shared").register(meters);
      this.sharedMisses = Counter.builder("rag.cache.misses")
          .tag("cache", name).tag("tier", "shared").register(meters);
      this.sharedErrors = Counter.builder("rag.cache.errors")
          .tag("cache", name).tag("tier", "shared").register(meters);
      this.cache = Caffeine.newBuilder()
          .maximumSize(maximumEntries)
          .expireAfterWrite(ttl)
          .executor(Runnable::run)
          .evictionListener((key, value, cause) -> localEvictions.increment())
          .build();
      Gauge.builder("rag.cache.entries", this, LocalCache::size)
          .tag("cache", name)
          .register(meters);
    }

    Optional<V> get(K key) {
      V value = cache.getIfPresent(key);
      if (value == null) {
        localMisses.increment();
        return Optional.empty();
      }
      localHits.increment();
      return Optional.of(value);
    }

    void put(K key, V value) {
      cache.put(key, value);
      cache.cleanUp();
    }

    int size() {
      cache.cleanUp();
      return Math.toIntExact(cache.estimatedSize());
    }

    void cleanUp() {
      cache.cleanUp();
    }

    void recordSharedHit() {
      sharedHits.increment();
    }

    void recordSharedMiss() {
      sharedMisses.increment();
    }

    void recordSharedError() {
      sharedErrors.increment();
    }
  }
}
