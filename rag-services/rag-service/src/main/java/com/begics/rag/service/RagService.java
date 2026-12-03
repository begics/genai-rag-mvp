package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class RagService {
  private final Retriever retriever;
  private final ChatModel chat;
  private final RequestGuardrails requestGuardrails;
  private final GroundingVerifier groundingVerifier;
  private final RagQueryCache queryCache;
  private final TraceOperations tracing;
  private final ImprovementStore improvementStore;

  @Autowired
  public RagService(
      Retriever retriever, ChatModel chat,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier,
      RagQueryCache queryCache, OpenTelemetry openTelemetry, ImprovementStore improvementStore) {
    this.retriever = retriever;
    this.chat = chat;
    this.requestGuardrails = requestGuardrails;
    this.groundingVerifier = groundingVerifier;
    this.queryCache = queryCache;
    this.tracing = new TraceOperations(openTelemetry);
    this.improvementStore = improvementStore;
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
      span.setAttribute("rag.assistant_mode", assistantModeLabel(assistantMode));
      return executeQuery(question, searchQueries, workspaceId, filter, assistantMode, span);
    });
  }

  private ApiModels.QueryResponse executeQuery(
      String question, List<String> searchQueries, UUID workspaceId,
      DocumentStore.DocumentFilter filter, String assistantMode, Span querySpan) {
    validateQuestion(question);
    String assistantInstruction = assistantInstruction(assistantMode);
    String activePrompt = improvementStore.activePrompt(workspaceId);
    if (activePrompt != null && !activePrompt.isBlank()) {
      assistantInstruction = activePrompt + "\n" + assistantInstruction;
    }
    RetrievalResult retrieval = retriever.retrieve(
        new RetrievalRequest(question, searchQueries, workspaceId, filter));
    querySpan.setAttribute("rag.retrieval.unique_candidate_count", retrieval.uniqueCandidateCount());
    List<RetrievedChunk> matches = retrieval.chunks();
    if (matches.isEmpty()) {
      querySpan.setAttribute("rag.outcome", "no_evidence");
      return new ApiModels.QueryResponse("I could not find an answer in the indexed sources.", List.of());
    }
    String context = matches.stream()
        .map(RetrievedChunk::content)
        .collect(Collectors.joining("\n", "", "\n"));
    List<ApiModels.SourceReference> sources = matches.stream()
        .map(match -> new ApiModels.SourceReference(
            match.documentId(), displayFilename(match.source()), match.chunk(), match.content()))
        .toList();
    String effectiveQuestion = assistantInstruction + question;
    String answerCacheKey = queryCache.answerKey(workspaceId.toString(), effectiveQuestion, sources);
    var cachedAnswer = queryCache.answer(answerCacheKey);
    if (cachedAnswer.isPresent()) {
      querySpan.setAttribute("rag.answer.cache_hit", true);
      querySpan.setAttribute("rag.outcome", "cached");
      return cachedAnswer.get();
    }
    querySpan.setAttribute("rag.answer.cache_hit", false);
    String answer = tracing.span("rag.answer", span -> {
      span.setAttribute("rag.model_role", "answer");
      span.setAttribute("rag.answer.source_count", sources.size());
      return chat.answer(effectiveQuestion, context);
    });
    boolean grounded = tracing.span("rag.grounding", span -> {
      span.setAttribute("rag.grounding.source_count", sources.size());
      return groundingVerifier.isGrounded(question, answer, context);
    });
    if (!grounded) {
      querySpan.setAttribute("rag.outcome", "ungrounded");
      return new ApiModels.QueryResponse(
          "I could not verify that the retrieved evidence supports a reliable answer.", sources);
    }
    ApiModels.QueryResponse response = new ApiModels.QueryResponse(answer, sources);
    queryCache.cacheAnswer(answerCacheKey, response);
    querySpan.setAttribute("rag.outcome", "answered");
    querySpan.setAttribute("rag.answer.source_count", sources.size());
    return response;
  }

  public void validateQuestion(String question) {
    requestGuardrails.validateQuestion(question);
  }

  private static String assistantInstruction(String mode) {
    if (mode == null || mode.isBlank() || mode.equalsIgnoreCase("general")) {
      return "";
    }
    return switch (mode.toLowerCase(java.util.Locale.ROOT)) {
      case "support" -> "Answer as a product support assistant. Give concise troubleshooting steps and state "
          + "when the indexed sources do not establish a solution. Question: ";
      case "procedure" -> "Answer as a procedure assistant. Present supported steps in order, preserve warnings, "
          + "and do not invent missing steps. Question: ";
      case "summary" -> "Summarize only the retrieved source passages as concise key points and mention important "
          + "qualifications. Question: ";
      default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported assistant mode");
    };
  }

  private static String assistantModeLabel(String mode) {
    if (mode == null || mode.isBlank() || mode.equalsIgnoreCase("general")) {
      return "general";
    }
    return switch (mode.toLowerCase(java.util.Locale.ROOT)) {
      case "support", "procedure", "summary" -> mode.toLowerCase(java.util.Locale.ROOT);
      default -> "invalid";
    };
  }

  private static String displayFilename(String source) {
    int separator = source.lastIndexOf('/');
    return separator >= 0 ? source.substring(separator + 1) : source;
  }

  public ApiModels.QueryResponse query(ApiModels.QueryRequest request) {
    return query(request, WorkspaceAccessService.LEGACY_WORKSPACE_ID);
  }
}
