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
import com.begics.rag.retrieval.RetrievalAssessment;
import com.begics.rag.retrieval.RetrievalCorrection;
import org.springframework.beans.factory.ObjectProvider;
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
  private final PaperSuggester paperSuggester;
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
      OpenTelemetry openTelemetry, MeterRegistry meters, ObjectProvider<PaperSuggester> paperSuggester) {
    this(retriever, generator, requestGuardrails, openTelemetry, meters, paperSuggester.getIfAvailable());
  }

  public RagService(
      Retriever retriever, Generator generator, RequestGuardrails requestGuardrails,
      OpenTelemetry openTelemetry, MeterRegistry meters) {
    this(retriever, generator, requestGuardrails, openTelemetry, meters, (PaperSuggester) null);
  }

  /** {@code paperSuggester} may be null: no paper suggestions are offered then. */
  public RagService(
      Retriever retriever, Generator generator, RequestGuardrails requestGuardrails,
      OpenTelemetry openTelemetry, MeterRegistry meters, PaperSuggester paperSuggester) {
    this.retriever = retriever;
    this.generator = generator;
    this.paperSuggester = paperSuggester;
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
      queryDurationTimer(outcome.label());
    }
    queryDurationTimer("error");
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

  ApiModels.QueryResponse query(ApiModels.QueryRequest request, UUID workspaceId) {
    return execute(QueryCommand.direct(request, workspaceId, AnswerProgress.NONE)).response();
  }

  public QueryExecutionResult execute(QueryCommand command) {
    List<String> searchQueries = command.searchQueries();
    Timer.Sample sample = Timer.start(meters);
    String[] outcomeLabel = {"error"};
    try {
      return tracing.span("rag.query", span -> {
        span.setAttribute("rag.search_query_count", searchQueries.size());
        span.setAttribute("rag.assistant_mode", AssistantPrompt.modeLabel(command.assistantMode()));
        QueryExecutionResult result =
            executeQuery(command, span);
        span.setAttribute("rag.outcome", result.outcome().label());
        outcomeCounters.get(result.outcome()).increment();
        outcomeLabel[0] = result.outcome().label();
        return result;
      });
    } catch (RuntimeException | Error failure) {
      queryErrors.increment();
      throw failure;
    } finally {
      sample.stop(queryDurationTimer(outcomeLabel[0]));
    }
  }

  public ApiModels.QueryResponse answer(QueryCommand command) {
    return execute(command).response();
  }

  private Timer queryDurationTimer(String outcome) {
    return Timer.builder("rag.query.duration")
        .description("End-to-end RAG query duration by bounded execution outcome")
        .tag("outcome", outcome)
        .publishPercentileHistogram()
        .serviceLevelObjectives(Duration.ofSeconds(1), Duration.ofSeconds(5),
            Duration.ofSeconds(15), Duration.ofSeconds(30), Duration.ofSeconds(60))
        .register(meters);
  }

  private QueryExecutionResult executeQuery(QueryCommand command, Span querySpan) {
    String question = command.question();
    validateQuestion(question);
    AssistantPrompt.requireSupportedMode(command.assistantMode());
    RetrievalResult retrieval = QueryDiagnosticContext.stage("search", () -> retriever.retrieve(
        new RetrievalRequest(question, command.searchQueries(), command.workspaceId(), command.filter(), null,
            command.preset())));
    querySpan.setAttribute("rag.retrieval.unique_candidate_count", retrieval.uniqueCandidateCount());
    recordRetrievalStage("search", retrieval.searchDurationMs());
    recordRetrievalStage("rerank", retrieval.rerankDurationMs());
    returnedChunks.record(retrieval.chunks().size());
    ApiModels.RetrievalCheck check = check(retrieval.correction(), command, querySpan);
    if (retrieval.chunks().isEmpty()) {
      ApiModels.ExecutionMetadata metadata = check == null ? null
          : new ApiModels.ExecutionMetadata(null, null, null, null, null, null, null, check);
      return new QueryExecutionResult(new ApiModels.QueryResponse(NO_EVIDENCE_ANSWER, List.of(), metadata),
          QueryExecutionResult.Outcome.NO_EVIDENCE);
    }
    GenerationResult generation = generator.generate(
        new GenerationRequest(question, command.assistantMode(), command.workspaceId(), retrieval.chunks(),
            command.promptVersion(),
            retrieval.searchDurationMs(), retrieval.rerankDurationMs(), command.noCache()),
        command.progress()::draft);
    QueryExecutionResult.Outcome outcome = switch (generation.outcome()) {
      case UNGROUNDED -> QueryExecutionResult.Outcome.UNGROUNDED;
      case ANSWERED -> QueryExecutionResult.Outcome.ANSWERED;
      case CACHED -> QueryExecutionResult.Outcome.CACHED;
    };
    querySpan.setAttribute("rag.answer.cache_hit", outcome == QueryExecutionResult.Outcome.CACHED);
    if (outcome == QueryExecutionResult.Outcome.ANSWERED) {
      querySpan.setAttribute("rag.answer.source_count", generation.response().sources().size());
    }
    return new QueryExecutionResult(withCheck(generation.response(), check), outcome);
  }

  /** The evidence check for the response, with paper suggestions when the workspace had nothing fitting. */
  private ApiModels.RetrievalCheck check(RetrievalCorrection correction, QueryCommand command, Span querySpan) {
    if (correction == null) return null;
    querySpan.setAttribute("rag.crag.verdict", correction.verdict().name());
    querySpan.setAttribute("rag.crag.searched_again", correction.searchedAgain());
    ApiModels.RetrievalCheck check = new ApiModels.RetrievalCheck(correction.verdict().name(),
        correction.firstVerdict().name(), correction.searchedAgain(), correction.rewrittenQueries(),
        correction.missing(), correction.topScore(), List.of());
    // Only a rewritten keyword search leaves the system, never the question, and only for accounts that may import.
    if (paperSuggester != null && command.mayImportPapers()
        && correction.verdict() == RetrievalAssessment.Verdict.INCORRECT && !correction.rewrittenQueries().isEmpty()) {
      List<ApiModels.PaperSuggestion> papers = tracing.span("rag.crag.suggest",
          span -> paperSuggester.suggest(correction.rewrittenQueries().getFirst()));
      querySpan.setAttribute("rag.crag.suggestion_count", papers.size());
      check = check.withSuggestions(papers);
    }
    return check;
  }

  private static ApiModels.QueryResponse withCheck(ApiModels.QueryResponse response, ApiModels.RetrievalCheck check) {
    if (check == null) return response;
    ApiModels.ExecutionMetadata metadata = response.executionMetadata() == null
        ? new ApiModels.ExecutionMetadata(null, null, null, null, null, null, null, check)
        : response.executionMetadata().withRetrieval(check);
    return new ApiModels.QueryResponse(response.answer(), response.sources(), metadata);
  }

  private void recordRetrievalStage(String stage, Long millis) {
    if (millis == null) return;
    Timer.builder("rag.query.stage.duration")
        .description("Duration of one RAG query stage")
        .tag("stage", stage)
        .publishPercentileHistogram()
        .register(meters)
        .record(Duration.ofMillis(millis));
  }

  public void validateQuestion(String question) {
    requestGuardrails.validateQuestion(question);
  }

}
