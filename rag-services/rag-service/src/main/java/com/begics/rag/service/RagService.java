package com.begics.rag.service;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.generation.*;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.retrieval.HybridRetriever;
import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.ImprovementStore;
import com.begics.rag.store.NoopImprovementStore;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;

@Service
public class RagService {
  static final String NO_EVIDENCE_ANSWER = "I could not find an answer in the indexed sources.";

  private final Retriever retriever;
  private final Generator generator;
  private final RequestGuardrails requestGuardrails;
  private final TraceOperations tracing;
  private final MeterRegistry meters;
  private final Counter queryErrors;
  private final DistributionSummary returnedChunks;
  private final EnumMap<QueryExecutionResult.Outcome, Counter> outcomeCounters =
      new EnumMap<>(QueryExecutionResult.Outcome.class);

  @Autowired
  public RagService(
      Retriever retriever, Generator generator, RequestGuardrails requestGuardrails,
      OpenTelemetry openTelemetry, MeterRegistry meters) {
    this.retriever = retriever;
    this.generator = generator;
    this.requestGuardrails = requestGuardrails;
    this.tracing = new TraceOperations(openTelemetry);
    this.meters = meters;
    this.queryErrors = Counter.builder("rag.query.errors")
        .description("Failed query executions, not answer correctness failures").register(meters);
    this.returnedChunks = DistributionSummary.builder("rag.retrieval.returned.chunks")
        .description("Chunks supplied to generation per retrieval")
        .serviceLevelObjectives(1, 3, 5, 10, 20).register(meters);
    for (QueryExecutionResult.Outcome outcome : QueryExecutionResult.Outcome.values()) {
      outcomeCounters.put(outcome, Counter.builder("rag.query.outcomes")
          .description("Completed RAG queries by outcome; ungrounded and cached rates guide generation cost work")
          .tag("outcome", outcome.label())
          .register(meters));
    }
  }

  public RagService(
      Retriever retriever, Generator generator, RequestGuardrails requestGuardrails,
      OpenTelemetry openTelemetry) {
    this(retriever, generator, requestGuardrails, openTelemetry, new SimpleMeterRegistry());
  }

  public RagService(
      Retriever retriever, ChatModel chat,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier,
      RagQueryCache queryCache, OpenTelemetry openTelemetry, ImprovementStore improvementStore) {
    this(retriever,
        new GroundedGenerator(
            chat, groundingVerifier, queryCache, new AssistantPrompt(improvementStore), openTelemetry),
        requestGuardrails, openTelemetry);
  }

  public RagService(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier,
      RagQueryCache queryCache, OpenTelemetry openTelemetry, ImprovementStore improvementStore) {
    this(new HybridRetriever(store, embeddings, reranker, queryCache, improvementStore, openTelemetry),
        chat, requestGuardrails, groundingVerifier, queryCache, openTelemetry, improvementStore);
  }

  public RagService(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier, RagQueryCache queryCache) {
    this(store, embeddings, chat, reranker, requestGuardrails, groundingVerifier,
        queryCache, OpenTelemetry.noop(), new NoopImprovementStore());
  }

  public RagService(DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
           Reranker reranker,
           RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier) {
    this(store, embeddings, chat, reranker, requestGuardrails, groundingVerifier,
        new RagQueryCache(1_000, Duration.ofMinutes(5), new SimpleMeterRegistry()),
        OpenTelemetry.noop(), new NoopImprovementStore());
  }

  public RagService(DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
           Reranker reranker) {
    this(store, embeddings, chat, reranker,
        new RequestGuardrails(""), (question, answer, context) -> true,
        new RagQueryCache(1_000, Duration.ofMinutes(5), new SimpleMeterRegistry()),
        OpenTelemetry.noop(), new NoopImprovementStore());
  }

  public ApiModels.QueryResponse query(ApiModels.QueryRequest request, UUID workspaceId) {
    return query(request, workspaceId, new DocumentStore.DocumentFilter(request.source(), request.documentType()));
  }

  public ApiModels.QueryResponse query(
      ApiModels.QueryRequest request, UUID workspaceId, DocumentStore.DocumentFilter filter) {
    return query(request, workspaceId, filter, AnswerProgress.NONE);
  }

  public ApiModels.QueryResponse query(
      ApiModels.QueryRequest request, UUID workspaceId, AnswerProgress progress) {
    return query(request, workspaceId,
        new DocumentStore.DocumentFilter(request.source(), request.documentType()), progress);
  }

  private ApiModels.QueryResponse query(
      ApiModels.QueryRequest request, UUID workspaceId, DocumentStore.DocumentFilter filter,
      AnswerProgress progress) {
    return queryWithSearchQueries(request.question(), List.of(request.question()), workspaceId,
        filter, request.assistantMode(), progress, request.chatModel(), request.promptVersion()).response();
  }

  QueryExecutionResult queryWithSearchQueries(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode) {
    return queryWithSearchQueries(
        question, searchQueries, workspaceId, filter, assistantMode, AnswerProgress.NONE);
  }

  QueryExecutionResult queryWithSearchQueries(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode, AnswerProgress progress) {
    return queryWithSearchQueries(question, searchQueries, workspaceId, filter, assistantMode, progress, null);
  }

  QueryExecutionResult queryWithSearchQueries(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode, AnswerProgress progress, String chatModel) {
    return queryWithSearchQueries(question, searchQueries, workspaceId, filter, assistantMode,
        progress, chatModel, null);
  }

  QueryExecutionResult queryWithSearchQueries(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode, AnswerProgress progress, String chatModel,
      String promptVersion) {
    validateModel(chatModel);
    Timer.Sample sample = Timer.start(meters);
    String[] outcomeLabel = {"error"};
    try {
      return tracing.span("rag.query", span -> {
        span.setAttribute("rag.search_query_count", searchQueries.size());
        span.setAttribute("rag.assistant_mode", AssistantPrompt.modeLabel(assistantMode));
        QueryExecutionResult result =
            executeQuery(question, searchQueries, workspaceId, filter, assistantMode, span, progress,
                chatModel, promptVersion);
        span.setAttribute("rag.outcome", result.outcome().label());
        outcomeCounters.get(result.outcome()).increment();
        outcomeLabel[0] = result.outcome().label();
        return result;
      });
    } catch (RuntimeException | Error failure) {
      queryErrors.increment();
      throw failure;
    } finally {
      sample.stop(Timer.builder("rag.query.duration")
          .description("End-to-end RAG query duration by bounded execution outcome")
          .tag("outcome", outcomeLabel[0])
          .publishPercentileHistogram()
          .serviceLevelObjectives(Duration.ofSeconds(1), Duration.ofSeconds(5),
              Duration.ofSeconds(15), Duration.ofSeconds(30), Duration.ofSeconds(60))
          .register(meters));
    }
  }

  private QueryExecutionResult executeQuery(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode, Span querySpan, AnswerProgress progress,
      String chatModel, String promptVersion) {
    validateQuestion(question);
    AssistantPrompt.requireSupportedMode(assistantMode);
    RetrievalResult retrieval = QueryDiagnosticContext.stage("search", () -> retriever.retrieve(
        new RetrievalRequest(question, searchQueries, workspaceId, filter)));
    querySpan.setAttribute("rag.retrieval.unique_candidate_count", retrieval.uniqueCandidateCount());
    returnedChunks.record(retrieval.chunks().size());
    if (retrieval.chunks().isEmpty()) {
      return new QueryExecutionResult(new ApiModels.QueryResponse(NO_EVIDENCE_ANSWER, List.of()),
          QueryExecutionResult.Outcome.NO_EVIDENCE);
    }
    GenerationResult generation = generator.generate(
        new GenerationRequest(question, assistantMode, workspaceId, retrieval.chunks(), chatModel, promptVersion,
            retrieval.searchDurationMs(), retrieval.rerankDurationMs()),
        progress::draft);
    QueryExecutionResult.Outcome outcome = switch (generation.outcome()) {
      case UNGROUNDED -> QueryExecutionResult.Outcome.UNGROUNDED;
      case ANSWERED -> QueryExecutionResult.Outcome.ANSWERED;
      case CACHED -> QueryExecutionResult.Outcome.CACHED;
    };
    querySpan.setAttribute("rag.answer.cache_hit", outcome == QueryExecutionResult.Outcome.CACHED);
    if (outcome == QueryExecutionResult.Outcome.ANSWERED) {
      querySpan.setAttribute("rag.answer.source_count", generation.response().sources().size());
    }
    return new QueryExecutionResult(generation.response(), outcome);
  }

  public void validateQuestion(String question) {
    requestGuardrails.validateQuestion(question);
  }

  public void validateModel(String model) {
    if (model == null || model.isBlank()) return;
    try {
      generator.validateModel(model);
    } catch (IllegalArgumentException exception) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, "Answer model is not enabled");
    }
  }
}
