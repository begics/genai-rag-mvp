package com.begics.rag.retrieval;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.store.ChunkSearch;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.ImprovementStore;
import io.opentelemetry.api.OpenTelemetry;
import java.util.LinkedHashMap;
import java.util.List;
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
    int candidateResults = config.candidateResults();
    int maxResults = config.maxResults();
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
    LinkedHashMap<String, RetrievedChunk> uniqueCandidates = new LinkedHashMap<>();
    for (int i = 0; i < searchQueries.size(); i++) {
      String searchQuery = searchQueries.get(i);
      float[] searchEmbedding = searchEmbeddings.get(i);
      List<RetrievedChunk> results = tracing.span("rag.retrieval", span -> {
        span.setAttribute("rag.retrieval.limit", candidateResults);
        span.setAttribute("rag.retrieval.filtered", filtered);
        List<RetrievedChunk> retrieved = filtered
            ? search.search(request.workspaceId(), searchQuery, searchEmbedding,
                embeddings.modelId(), candidateResults, filter)
            : search.search(request.workspaceId(), searchQuery, searchEmbedding,
                embeddings.modelId(), candidateResults);
        span.setAttribute("rag.retrieval.result_count", retrieved.size());
        return retrieved;
      });
      for (RetrievedChunk result : results) {
        uniqueCandidates.putIfAbsent(result.documentId() + ":" + result.chunk(), result);
      }
    }
    List<RetrievedChunk> matches = tracing.span("rag.rerank", span -> {
      span.setAttribute("rag.rerank.candidate_count", uniqueCandidates.size());
      span.setAttribute("rag.rerank.result_limit", maxResults);
      List<RetrievedChunk> reranked =
          reranker.rerank(request.question(), List.copyOf(uniqueCandidates.values()), maxResults);
      span.setAttribute("rag.rerank.result_count", reranked.size());
      return reranked;
    });
    return new RetrievalResult(matches, uniqueCandidates.size());
  }

  private static boolean isFiltered(DocumentStore.DocumentFilter filter) {
    return filter != null && ((filter.source() != null && !filter.source().isBlank())
        || (filter.documentType() != null && !filter.documentType().isBlank()));
  }
}
