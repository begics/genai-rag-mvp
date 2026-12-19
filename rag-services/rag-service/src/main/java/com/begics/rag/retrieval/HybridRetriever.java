package com.begics.rag.retrieval;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.store.ChunkSearch;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.ImprovementStore;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Context;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Embeds the search queries, runs hybrid (vector + keyword) search per query, de-duplicates
 * candidates and reranks them down to the workspace's configured result limit.
 */
@Component
public class HybridRetriever implements Retriever {
  private final ChunkSearch search;
  private final EmbeddingModel embeddings;
  private final Reranker reranker;
  private final RagQueryCache queryCache;
  private final ImprovementStore improvementStore;
  private final TraceOperations tracing;
  private final QueryPreparation queryPreparation;

  @Autowired
  public HybridRetriever(
      ChunkSearch search, EmbeddingModel embeddings, Reranker reranker,
      RagQueryCache queryCache, ImprovementStore improvementStore, OpenTelemetry openTelemetry,
      ObjectProvider<QueryPreparation> queryPreparation) {
    this(search, embeddings, reranker, queryCache, improvementStore, openTelemetry,
        queryPreparation.getIfAvailable(() -> QueryPreparation.IDENTITY));
  }

  public HybridRetriever(
      ChunkSearch search, EmbeddingModel embeddings, Reranker reranker,
      RagQueryCache queryCache, ImprovementStore improvementStore, OpenTelemetry openTelemetry) {
    this(search, embeddings, reranker, queryCache, improvementStore, openTelemetry, QueryPreparation.IDENTITY);
  }

  public HybridRetriever(
      ChunkSearch search, EmbeddingModel embeddings, Reranker reranker,
      RagQueryCache queryCache, ImprovementStore improvementStore, OpenTelemetry openTelemetry,
      QueryPreparation queryPreparation) {
    this.search = search;
    this.embeddings = embeddings;
    this.reranker = reranker;
    this.queryCache = queryCache;
    this.improvementStore = improvementStore;
    this.tracing = new TraceOperations(openTelemetry);
    this.queryPreparation = queryPreparation;
  }

  @Override
  public RetrievalResult retrieve(RetrievalRequest request) {
    RetrievalConfig config = improvementStore.retrievalConfig(request.workspaceId());
    int candidateResults = request.candidateResults() == null
        ? config.candidateResults()
        : Math.min(RetrievalConfig.MAX_CANDIDATE_RESULTS, Math.max(config.candidateResults(), request.candidateResults()));
    int maxResults = config.maxResults();
    long searchStarted = System.nanoTime();
    List<String> searchQueries = queryPreparation.prepare(request.question(), request.searchQueries());
    DocumentStore.DocumentFilter filter = request.filter();
    boolean filtered = isFiltered(filter);
    List<float[]> searchEmbeddings = queryCache.embeddings(
        embeddings.modelId(), searchQueries, missing -> tracing.span("rag.embedding", span -> {
          span.setAttribute("rag.model", embeddings.modelId());
          span.setAttribute("rag.embedding.input_count", missing.size());
          return missing.size() == 1
              ? List.of(embeddings.embed(missing.get(0)))
              : embeddings.embedAll(missing);
        }));
    List<List<RetrievedChunk>> resultsPerQuery = searchAll(searchQueries, searchEmbeddings,
        query -> tracing.span("rag.retrieval", span -> {
        span.setAttribute("rag.retrieval.limit", candidateResults);
        span.setAttribute("rag.retrieval.filtered", filtered);
        List<RetrievedChunk> retrieved = filtered
            ? search.search(request.workspaceId(), query.text(), query.embedding(),
                embeddings.modelId(), candidateResults, filter)
            : search.search(request.workspaceId(), query.text(), query.embedding(),
                embeddings.modelId(), candidateResults);
        span.setAttribute("rag.retrieval.result_count", retrieved.size());
        return retrieved;
      }));
    LinkedHashMap<String, RetrievedChunk> uniqueCandidates = new LinkedHashMap<>();
    for (List<RetrievedChunk> results : resultsPerQuery) {
      for (RetrievedChunk result : results) {
        uniqueCandidates.putIfAbsent(result.documentId() + ":" + result.chunk(), result);
      }
    }
    long searchDurationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - searchStarted);
    long rerankStarted = System.nanoTime();
    List<RetrievedChunk> matches = QueryDiagnosticContext.stage("rerank", () -> tracing.span("rag.rerank", span -> {
      span.setAttribute("rag.rerank.candidate_count", uniqueCandidates.size());
      span.setAttribute("rag.rerank.result_limit", maxResults);
      List<RetrievedChunk> reranked =
          reranker.rerank(request.question(), List.copyOf(uniqueCandidates.values()), maxResults);
      span.setAttribute("rag.rerank.result_count", reranked.size());
      return reranked;
    }));
    long rerankDurationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - rerankStarted);
    return new RetrievalResult(matches, uniqueCandidates.size(), searchDurationMs, rerankDurationMs);
  }

  /**
   * Runs one search per prepared query. Multiple queries run concurrently on virtual threads with
   * the caller's trace context; results keep query order so de-duplication stays deterministic.
   */
  private static List<List<RetrievedChunk>> searchAll(
      List<String> queries, List<float[]> embeddings, Function<SearchQuery, List<RetrievedChunk>> searchOne) {
    if (queries.size() == 1) {
      return List.of(searchOne.apply(new SearchQuery(queries.get(0), embeddings.get(0))));
    }
    Context context = Context.current();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<List<RetrievedChunk>>> futures = new ArrayList<>(queries.size());
      for (int i = 0; i < queries.size(); i++) {
        SearchQuery query = new SearchQuery(queries.get(i), embeddings.get(i));
        futures.add(executor.submit(context.wrap(() -> searchOne.apply(query))));
      }
      List<List<RetrievedChunk>> results = new ArrayList<>(futures.size());
      for (Future<List<RetrievedChunk>> future : futures) {
        results.add(await(future, futures));
      }
      return results;
    }
  }

  private static List<RetrievedChunk> await(
      Future<List<RetrievedChunk>> future, List<Future<List<RetrievedChunk>>> all) {
    try {
      return future.get();
    } catch (InterruptedException exception) {
      all.forEach(other -> other.cancel(true));
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Retrieval interrupted", exception);
    } catch (ExecutionException exception) {
      all.forEach(other -> other.cancel(true));
      if (exception.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (exception.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Retrieval failed", exception.getCause());
    }
  }

  private record SearchQuery(String text, float[] embedding) {
  }

  private static boolean isFiltered(DocumentStore.DocumentFilter filter) {
    return filter != null && ((filter.source() != null && !filter.source().isBlank())
        || (filter.documentType() != null && !filter.documentType().isBlank()));
  }
}
