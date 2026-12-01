package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.ChatModel;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.GroundingVerifier;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.TraceOperations;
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
public class RagService implements IndexingTarget {
  private static final int REEMBED_BATCH_SIZE = 100;
  private static final int EMBEDDING_BATCH_SIZE = 100;
  private static final int MAX_DOCUMENT_CHUNKS = 10_000;
  private static final int MAX_TOTAL_CHUNK_CHARACTERS = 10_000_000;
  private final DocumentStore store;
  private final EmbeddingModel embeddings;
  private final ChatModel chat;
  private final Reranker reranker;
  private final RequestGuardrails requestGuardrails;
  private final GroundingVerifier groundingVerifier;
  private final RagQueryCache queryCache;
  private final TraceOperations tracing;
  private final ImprovementStore improvementStore;
  private final ApprovedDocumentChunkReader approvedChunks;

  @Autowired
  public RagService(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier,
      RagQueryCache queryCache, OpenTelemetry openTelemetry, ImprovementStore improvementStore,
      ApprovedDocumentChunkReader approvedChunks) {
    this.store = store; this.embeddings = embeddings; this.chat = chat;
    this.reranker = reranker;
    this.requestGuardrails = requestGuardrails;
    this.groundingVerifier = groundingVerifier;
    this.queryCache = queryCache;
    this.tracing = new TraceOperations(openTelemetry);
    this.improvementStore = improvementStore;
    this.approvedChunks = approvedChunks;
  }

  public RagService(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier, RagQueryCache queryCache) {
    this(store, embeddings, chat, reranker, requestGuardrails, groundingVerifier,
        queryCache, OpenTelemetry.noop(), new NoopImprovementStore(),
        (workspaceId, jobId) -> {
          throw new IllegalStateException("Approved document chunk reader is not configured");
        });
  }

  public RagService(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker, ApprovedDocumentChunkReader approvedChunks) {
    this(store, embeddings, chat, reranker,
        new RequestGuardrails(""), (question, answer, context) -> true,
        new RagQueryCache(1_000, Duration.ofMinutes(5), new SimpleMeterRegistry()),
        OpenTelemetry.noop(), new NoopImprovementStore(), approvedChunks);
  }

  public RagService(DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker,
      RequestGuardrails requestGuardrails, GroundingVerifier groundingVerifier) {
    this(store, embeddings, chat, reranker, requestGuardrails, groundingVerifier,
        new RagQueryCache(1_000, Duration.ofMinutes(5), new SimpleMeterRegistry()),
        OpenTelemetry.noop(), new NoopImprovementStore(),
        (workspaceId, jobId) -> {
          throw new IllegalStateException("Approved document chunk reader is not configured");
        });
  }

  public RagService(DocumentStore store, EmbeddingModel embeddings, ChatModel chat,
      Reranker reranker) {
    this(store, embeddings, chat, reranker,
        new RequestGuardrails(""), (question, answer, context) -> true,
        new RagQueryCache(1_000, Duration.ofMinutes(5), new SimpleMeterRegistry()),
        OpenTelemetry.noop(), new NoopImprovementStore(),
        (workspaceId, jobId) -> {
          throw new IllegalStateException("Approved document chunk reader is not configured");
        });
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
    RetrievalConfig retrievalConfig = improvementStore.retrievalConfig(workspaceId);
    int candidateResults = retrievalConfig.candidateResults();
    int maxResults = retrievalConfig.maxResults();
    java.util.LinkedHashMap<String, RetrievedChunk> uniqueCandidates = new java.util.LinkedHashMap<>();
    List<float[]> searchEmbeddings = queryCache.embeddings(
        embeddings.modelId(), searchQueries, missing -> tracing.span("rag.embedding", span -> {
          span.setAttribute("rag.model", embeddings.modelId());
          span.setAttribute("rag.embedding.input_count", missing.size());
          return missing.size() == 1
              ? List.of(embeddings.embed(missing.get(0)))
              : embeddings.embedAll(missing);
        }));
    for (int i = 0; i < searchQueries.size(); i++) {
      String searchQuery = searchQueries.get(i);
      float[] searchEmbedding = searchEmbeddings.get(i);
      List<RetrievedChunk> results = tracing.span("rag.retrieval", span -> {
        span.setAttribute("rag.retrieval.limit", candidateResults);
        span.setAttribute("rag.retrieval.filtered",
            filter != null && ((filter.source() != null && !filter.source().isBlank())
                || (filter.documentType() != null && !filter.documentType().isBlank())));
        List<RetrievedChunk> retrieved = filter == null
            || ((filter.source() == null || filter.source().isBlank())
                && (filter.documentType() == null || filter.documentType().isBlank()))
            ? store.search(workspaceId, searchQuery, searchEmbedding,
                embeddings.modelId(), candidateResults)
            : store.search(workspaceId, searchQuery, searchEmbedding,
                embeddings.modelId(), candidateResults, filter);
        span.setAttribute("rag.retrieval.result_count", retrieved.size());
        return retrieved;
      });
      for (RetrievedChunk result : results) {
        uniqueCandidates.putIfAbsent(result.documentId() + ":" + result.chunk(), result);
      }
    }
    querySpan.setAttribute("rag.retrieval.unique_candidate_count", uniqueCandidates.size());
    List<RetrievedChunk> matches = tracing.span("rag.rerank", span -> {
      span.setAttribute("rag.rerank.candidate_count", uniqueCandidates.size());
      span.setAttribute("rag.rerank.result_limit", maxResults);
      List<RetrievedChunk> reranked =
          reranker.rerank(question, List.copyOf(uniqueCandidates.values()), maxResults);
      span.setAttribute("rag.rerank.result_count", reranked.size());
      return reranked;
    });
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

  public ApiModels.ReindexResponse reindexMissingEmbeddings(UUID workspaceId) {
    return new ApiModels.ReindexResponse(reindexMissingEmbeddings(
        new IndexingTarget.ReindexRequest(workspaceId)).chunksEmbedded());
  }

  public IndexingTarget.ReindexResult reindexMissingEmbeddings(IndexingTarget.ReindexRequest request) {
    return tracing.span("rag.reembed", span -> {
      IndexingTarget.ReindexResult result = reembedMissingEmbeddings(request.workspaceId());
      span.setAttribute("rag.reembedded_chunk_count", result.chunksEmbedded());
      return result;
    });
  }

  private IndexingTarget.ReindexResult reembedMissingEmbeddings(UUID workspaceId) {
    int total = 0;
    List<DocumentStore.ChunkToEmbed> batch;
    while (!(batch = store.findChunksWithStaleEmbeddings(
        workspaceId, embeddings.modelId(), REEMBED_BATCH_SIZE)).isEmpty()) {
      List<DocumentStore.ChunkToEmbed> currentBatch = batch;
      List<float[]> vectors = tracing.span("rag.embedding", span -> {
        span.setAttribute("rag.model", embeddings.modelId());
        span.setAttribute("rag.embedding.input_count", currentBatch.size());
        return embeddings.embedAll(currentBatch.stream().map(DocumentStore.ChunkToEmbed::content).toList());
      });
      if (vectors.size() != batch.size()) {
        throw new IllegalStateException("Embedding provider returned a different number of vectors than inputs");
      }
      List<DocumentStore.EmbeddingUpdate> updates = new java.util.ArrayList<>(batch.size());
      for (int i = 0; i < batch.size(); i++) {
        updates.add(new DocumentStore.EmbeddingUpdate(batch.get(i).id(), vectors.get(i)));
      }
      tracing.span("rag.persist_embedding", () ->
          store.updateEmbeddings(workspaceId, updates, embeddings.modelId()));
      total += updates.size();
    }
    return new IndexingTarget.ReindexResult(total);
  }

  @Override
  public IndexingTarget.IndexingResult indexDocument(IndexingTarget.IndexDocumentRequest request) {
    if (request == null || request.workspaceId() == null || request.indexingJobId() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indexing request must identify its workspace and job");
    }
    var artifact = approvedChunks.readApprovedChunks(request.workspaceId(), request.indexingJobId());
    if (artifact == null || !request.workspaceId().equals(artifact.workspaceId())
        || !request.indexingJobId().equals(artifact.indexingJobId())
        || artifact.chunks() == null || artifact.chunks().isEmpty()
        || artifact.chunks().size() > MAX_DOCUMENT_CHUNKS) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "File service returned invalid approved chunks");
    }
    int totalCharacters = 0;
    for (int i = 0; i < artifact.chunks().size(); i++) {
      IndexingChunk chunk = artifact.chunks().get(i);
      if (chunk == null || chunk.sequence() != i || chunk.content() == null || chunk.content().isBlank()) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "File service returned invalid approved chunks");
      }
      if (chunk.pageNumber() != null && chunk.pageNumber() < 1
          || chunk.startTimeMillis() != null && chunk.startTimeMillis() < 0
          || chunk.endTimeMillis() != null && chunk.endTimeMillis() < 0
          || chunk.startTimeMillis() != null && chunk.endTimeMillis() != null
              && chunk.endTimeMillis() < chunk.startTimeMillis()) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "File service returned invalid chunk locations");
      }
      totalCharacters = Math.addExact(totalCharacters, chunk.content().length());
      if (totalCharacters > MAX_TOTAL_CHUNK_CHARACTERS) {
        throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Approved chunks exceed the size limit");
      }
    }
    List<String> chunks = artifact.chunks().stream().map(IndexingChunk::content).toList();
    return tracing.span("rag.index_document", span -> {
      List<float[]> vectors = embedInBatches(chunks);
      String documentId = tracing.span("rag.persist", ignored ->
          store.save(request.workspaceId(), request.source(), chunks, vectors, embeddings.modelId(),
              request.indexingJobId()));
      span.setAttribute("rag.indexed_chunk_count", chunks.size());
      return new IndexingTarget.IndexingResult(documentId, chunks.size());
    });
  }

  private List<float[]> embedInBatches(List<String> chunks) {
    List<float[]> vectors = new java.util.ArrayList<>(chunks.size());
    for (int start = 0; start < chunks.size(); start += EMBEDDING_BATCH_SIZE) {
      List<String> batch = chunks.subList(start, Math.min(start + EMBEDDING_BATCH_SIZE, chunks.size()));
      List<float[]> batchVectors = tracing.span("rag.embedding", span -> {
        span.setAttribute("rag.model", embeddings.modelId());
        span.setAttribute("rag.embedding.input_count", batch.size());
        return embeddings.embedAll(batch);
      });
      if (batchVectors.size() != batch.size()) {
        throw new IllegalStateException("Embedding provider returned a different number of vectors than inputs");
      }
      vectors.addAll(batchVectors);
    }
    return vectors;
  }
}
