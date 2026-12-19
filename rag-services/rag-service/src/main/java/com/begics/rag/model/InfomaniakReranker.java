package com.begics.rag.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.ProviderUsageRecorder;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

final class InfomaniakReranker implements Reranker {
  private final RestClient restClient;
  private final String rerankUrl;
  private final String apiKey;
  private final String model;
  private final ProviderTextRedactor redactor;
  private final ProviderCallLimiter limiter;
  private final TraceOperations tracing;
  private final ProviderUsageRecorder recorder;

  InfomaniakReranker(
      RestClient.Builder restClientBuilder, InfomaniakAiModels.InfomaniakAiProperties properties,
      ProviderTextRedactor redactor, ProviderCallLimiter limiter, TraceOperations tracing,
      ProviderUsageRecorder recorder) {
    this(restClientBuilder, properties.rerankUrl(), properties.apiKey(), properties.rerankModel(), redactor,
        limiter, tracing, recorder);
  }

  InfomaniakReranker(
      RestClient.Builder restClientBuilder, String rerankUrl, String apiKey, String model,
      ProviderTextRedactor redactor, ProviderCallLimiter limiter, TraceOperations tracing,
      ProviderUsageRecorder recorder) {
    this.restClient = restClientBuilder.build();
    this.rerankUrl = rerankUrl;
    this.apiKey = apiKey;
    this.model = model;
    this.redactor = redactor;
    this.limiter = limiter;
    this.tracing = tracing;
    this.recorder = recorder;
  }

  @Override
  public boolean scoresRelevance() {
    return true;
  }

  @Override
  public List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int limit) {
    if (candidates.isEmpty() || limit <= 0) {
      return List.of();
    }
    return limiter.call(ProviderCallLimiter.Operation.RERANK,
        () -> ProviderUsageCall.execute(recorder, tracing, "rerank", model, false, call -> {
          call.trackHttpClientInvocations();
          RerankRequest request = new RerankRequest(redactor.redact(query),
              candidates.stream().map(candidate -> redactor.redact(candidate.searchableContent())).toList(),
              model, limit);
          call.httpClientInvocation();
          RerankResponse result = restClient.post()
              .uri(rerankUrl)
              .contentType(MediaType.APPLICATION_JSON)
              .header("Authorization", "Bearer " + apiKey)
              .body(request)
              .retrieve()
              .body(RerankResponse.class);
          if (result != null && result.usage() != null) {
            call.input(result.usage().totalTokens());
          }
          if (result == null || result.results() == null) {
            throw new IllegalStateException("Infomaniak returned an empty reranking response");
          }
          return result.results().stream()
              .limit(limit)
              .map(item -> {
                if (item.index() < 0 || item.index() >= candidates.size()) {
                  throw new IllegalStateException("Infomaniak returned an invalid reranking result index");
                }
                RetrievedChunk candidate = candidates.get(item.index());
                return new RetrievedChunk(candidate.documentId(), candidate.source(),
                    candidate.chunk(), candidate.content(), item.relevanceScore(), candidate.pageNumber(),
                    candidate.searchContent());
              })
              .toList();
        }));
  }

  private record RerankRequest(String query, List<String> documents, String model, int top_n) {}
  private record RerankResponse(List<RerankResult> results, RerankUsage usage) {}
  private record RerankUsage(@JsonProperty("total_tokens") Integer totalTokens) {}
  private record RerankResult(int index, @JsonProperty("relevance_score") double relevanceScore) {}
}
