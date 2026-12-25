package com.begics.rag.cache;

import com.begics.rag.contract.ApiModels;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
public final class RagQueryCache {
  private static final int DEFAULT_MAX_ENTRIES = 1_000;
  private static final int DEFAULT_TTL_SECONDS = 3_600;
  private static final int DEFAULT_EMBEDDING_TTL_SECONDS = 604_800;
  private static final TypeReference<ApiModels.QueryResponse> QUERY_RESPONSE_TYPE = new TypeReference<>() {};
  private final LocalCache<String, float[]> embeddings;
  private final LocalCache<String, ApiModels.QueryResponse> answers;
  private final SharedCacheTier shared;
  private final Duration answerTtl;
  private final Duration embeddingTtl;
  private final ObjectMapper objectMapper;

  @Autowired
  public RagQueryCache(
      Environment environment, ObjectProvider<MeterRegistry> meterRegistry,
      StringRedisTemplate redis, ObjectMapper objectMapper) {
    this(
        environment.getProperty("rag.cache.max-entries", Integer.class, DEFAULT_MAX_ENTRIES),
        Duration.ofSeconds(environment.getProperty(
            "rag.cache.ttl-seconds", Integer.class, DEFAULT_TTL_SECONDS)),
        Duration.ofSeconds(environment.getProperty(
            "rag.cache.embedding-ttl-seconds", Integer.class, DEFAULT_EMBEDDING_TTL_SECONDS)),
        meterRegistry.getIfAvailable(SimpleMeterRegistry::new), redis, objectMapper);
  }

  public RagQueryCache(int maxEntries, Duration ttl, MeterRegistry meterRegistry) {
    this(maxEntries, ttl, meterRegistry, null, new ObjectMapper());
  }

  RagQueryCache(
      int maxEntries, Duration ttl, MeterRegistry meterRegistry,
      StringRedisTemplate redis, ObjectMapper objectMapper) {
    this(maxEntries, ttl, ttl, meterRegistry, redis, objectMapper);
  }

  /**
   * A vector depends only on the model and the text, so it is kept for days; an answer for at most an hour.
   */
  RagQueryCache(
      int maxEntries, Duration ttl, Duration embeddingTtl, MeterRegistry meterRegistry,
      StringRedisTemplate redis, ObjectMapper objectMapper) {
    if (maxEntries < 1 || maxEntries > 10_000 || ttl == null || ttl.isNegative() || ttl.isZero()
        || ttl.compareTo(Duration.ofHours(1)) > 0
        || embeddingTtl == null || embeddingTtl.isNegative() || embeddingTtl.isZero()
        || embeddingTtl.compareTo(Duration.ofDays(30)) > 0 || meterRegistry == null || objectMapper == null) {
      throw new IllegalArgumentException("RAG cache limits must be positive and within their configured bounds");
    }
    this.embeddings = new LocalCache<>("embedding", maxEntries, embeddingTtl, meterRegistry);
    this.answers = new LocalCache<>("answer", maxEntries, ttl, meterRegistry);
    this.shared = new SharedCacheTier(redis);
    this.answerTtl = ttl;
    this.embeddingTtl = embeddingTtl;
    this.objectMapper = objectMapper;
  }

  public float[] embedding(String modelId, String text, Supplier<float[]> compute) {
    String key = fingerprint(modelId, text);
    Optional<float[]> cached = cachedEmbedding(key);
    if (cached.isPresent()) {
      return cached.get();
    }
    float[] vector = Objects.requireNonNull(compute.get(), "Embedding model returned null");
    storeEmbedding(key, vector);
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
      Optional<float[]> cached = cachedEmbedding(key);
      if (cached.isPresent()) {
        results[i] = cached.get();
        continue;
      }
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
        storeEmbedding(key, vector);
        for (int targetIndex : missedByKey.get(key)) {
          results[targetIndex] = vector.clone();
        }
      }
    }
    return Arrays.asList(results);
  }

  public Optional<ApiModels.QueryResponse> answer(String key) {
    return lookupAnswer(key);
  }

  public Optional<ApiModels.QueryResponse> answer(String workspaceId, String key) {
    return lookupAnswer(scopedKey(workspaceId, key));
  }

  private Optional<ApiModels.QueryResponse> lookupAnswer(String storageKey) {
    Optional<ApiModels.QueryResponse> cached = answers.get(storageKey);
    if (cached.isPresent()) {
      return cached;
    }
    Optional<ApiModels.QueryResponse> sharedAnswer = sharedGetAnswer(storageKey);
    if (sharedAnswer.isPresent()) {
      ApiModels.QueryResponse copy = copyResponse(sharedAnswer.get());
      answers.put(storageKey, copy);
      answers.recordSharedHit();
      return Optional.of(copy);
    }
    answers.recordSharedMiss();
    return Optional.empty();
  }

  public void cacheAnswer(String key, ApiModels.QueryResponse response) {
    storeAnswer(key, response);
  }

  public void cacheAnswer(String workspaceId, String key, ApiModels.QueryResponse response) {
    storeAnswer(scopedKey(workspaceId, key), response);
  }

  private void storeAnswer(String storageKey, ApiModels.QueryResponse response) {
    ApiModels.QueryResponse copy = copyResponse(response);
    answers.put(storageKey, copy);
    sharedPutAnswer(storageKey, copy);
  }

  public void invalidateWorkspaceAnswers(java.util.UUID workspaceId) {
    if (workspaceId != null) {
      invalidateWorkspaceAnswers(workspaceId.toString());
    }
  }

  public void invalidateWorkspaceAnswers(String workspaceId) {
    if (workspaceId == null || workspaceId.isBlank()) {
      return;
    }
    String prefix = workspaceId + ":";
    answers.invalidatePrefix(prefix);
    shared.deleteByPrefix("answer", prefix, answers::recordSharedError);
  }

  private static String scopedKey(String workspaceId, String key) {
    return Objects.requireNonNull(workspaceId, "workspaceId") + ":" + Objects.requireNonNull(key, "key");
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

  /** Looks up the local tier, then the shared tier; a shared hit is copied into the local tier. */
  private Optional<float[]> cachedEmbedding(String key) {
    Optional<float[]> cached = embeddings.get(key);
    if (cached.isPresent()) {
      return Optional.of(cached.get().clone());
    }
    Optional<float[]> sharedVector = shared.read(
        "embedding", key, value -> VectorCodec.decode(value, objectMapper), embeddings::recordSharedError);
    if (sharedVector.isPresent()) {
      embeddings.put(key, sharedVector.get().clone());
      embeddings.recordSharedHit();
      return Optional.of(sharedVector.get().clone());
    }
    embeddings.recordSharedMiss();
    return Optional.empty();
  }

  private void storeEmbedding(String key, float[] vector) {
    embeddings.put(key, vector.clone());
    shared.write("embedding", key, embeddingTtl, () -> VectorCodec.encode(vector), embeddings::recordSharedError);
  }

  private Optional<ApiModels.QueryResponse> sharedGetAnswer(String key) {
    return shared.read("answer", key,
        value -> objectMapper.readValue(value, QUERY_RESPONSE_TYPE), answers::recordSharedError);
  }

  private void sharedPutAnswer(String key, ApiModels.QueryResponse value) {
    shared.write("answer", key, answerTtl, () -> objectMapper.writeValueAsString(value), answers::recordSharedError);
  }

  private static ApiModels.QueryResponse copyResponse(ApiModels.QueryResponse response) {
    return new ApiModels.QueryResponse(
        response.answer(), List.copyOf(response.sources()), response.executionMetadata());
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

    void invalidatePrefix(String prefix) {
      cache.asMap().keySet().removeIf(key -> key instanceof String text && text.startsWith(prefix));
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
