package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.generation.AssistantPrompt;
import com.begics.rag.generation.GenerationRequest;
import com.begics.rag.generation.GenerationResult;
import com.begics.rag.generation.Generator;
import com.begics.rag.generation.GroundedGenerator;
import com.begics.rag.model.ChatModel;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.GroundingVerifier;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.retrieval.HybridRetriever;
import com.begics.rag.retrieval.RagQueryCache;
import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.ImprovementStore;
import com.begics.rag.store.NoopImprovementStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
public class RagService {
  static final String NO_EVIDENCE_ANSWER = "I could not find an answer in the indexed sources.";

  private final Retriever retriever;
  private final Generator generator;
  private final RequestGuardrails requestGuardrails;
  private final AssistantPrompt assistantPrompt;
  private final TraceOperations tracing;

  @Autowired
  public RagService(
      Retriever retriever, Generator generator, RequestGuardrails requestGuardrails,
      OpenTelemetry openTelemetry, ImprovementStore improvementStore) {
    this.retriever = retriever;
    this.generator = generator;
    this.requestGuardrails = requestGuardrails;
    this.assistantPrompt = new AssistantPrompt(improvementStore);
    this.tracing = new TraceOperations(openTelemetry);
  }

  public RagService(
      Retriever retriever, ChatModel chat,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier,
      RagQueryCache queryCache, OpenTelemetry openTelemetry, ImprovementStore improvementStore) {
    this(retriever, new GroundedGenerator(chat, groundingVerifier, queryCache, openTelemetry),
        requestGuardrails, openTelemetry, improvementStore);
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
    return queryWithSearchQueries(request.question(), List.of(request.question()), workspaceId,
        filter, request.assistantMode());
  }

  public ApiModels.QueryResponse queryWithSearchQueries(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode) {
    return tracing.span("rag.query", span -> {
      span.setAttribute("rag.search_query_count", searchQueries.size());
      span.setAttribute("rag.assistant_mode", AssistantPrompt.modeLabel(assistantMode));
      return executeQuery(question, searchQueries, workspaceId, filter, assistantMode, span);
    });
  }

  private ApiModels.QueryResponse executeQuery(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode, Span querySpan) {
    validateQuestion(question);
    String instruction = assistantPrompt.instruction(assistantMode, workspaceId);
    RetrievalResult retrieval = retriever.retrieve(
        new RetrievalRequest(question, searchQueries, workspaceId, filter));
    querySpan.setAttribute("rag.retrieval.unique_candidate_count", retrieval.uniqueCandidateCount());
    if (retrieval.chunks().isEmpty()) {
      querySpan.setAttribute("rag.outcome", "no_evidence");
      return new ApiModels.QueryResponse(NO_EVIDENCE_ANSWER, List.of());
    }
    GenerationResult generation = generator.generate(
        new GenerationRequest(question, instruction, workspaceId, retrieval.chunks()));
    querySpan.setAttribute("rag.answer.cache_hit", generation.outcome() == GenerationResult.Outcome.CACHED);
    querySpan.setAttribute("rag.outcome", generation.outcome().label());
    if (generation.outcome() == GenerationResult.Outcome.ANSWERED) {
      querySpan.setAttribute("rag.answer.source_count", generation.response().sources().size());
    }
    return generation.response();
  }

  public void validateQuestion(String question) {
    requestGuardrails.validateQuestion(question);
  }

  public ApiModels.QueryResponse query(ApiModels.QueryRequest request) {
    return query(request, WorkspaceAccessService.LEGACY_WORKSPACE_ID);
  }
}
