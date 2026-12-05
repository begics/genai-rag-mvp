package com.begics.rag.generation;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.store.DocumentStatisticsStore;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Builds the mode/workspace instruction and context prompt, calls the chat model, verifies grounding and caches verified answers. */
@Component
public class GroundedGenerator implements Generator {
  static final String UNGROUNDED_ANSWER =
      "I could not verify that the retrieved evidence supports a reliable answer.";

  private final ChatModel chat;
  private final GroundingVerifier groundingVerifier;
  private final RagQueryCache queryCache;
  private final AssistantPrompt assistantPrompt;
  private final TraceOperations tracing;
  private final BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata;

  @Autowired
  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry, DocumentStatisticsStore statistics) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry,
        (workspace, chunks) -> loadStatistics(statistics, workspace, chunks));
  }

  /** Constructs a generator without persisted metadata for isolated callers. */
  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry, (workspace, chunks) -> Map.of());
  }

  GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry,
      BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata) {
    this.chat = chat;
    this.assistantPrompt = assistantPrompt;
    this.groundingVerifier = groundingVerifier;
    this.queryCache = queryCache;
    this.tracing = new TraceOperations(openTelemetry);
    this.metadata = metadata;
  }

  @Override
  public void validateModel(String model) {
    chat.select(model);
  }

  @Override
  public GenerationResult generate(GenerationRequest request, Consumer<String> onDraft) {
    ChatModel selected = request.chatModel() == null || request.chatModel().isBlank()
        ? chat : chat.select(request.chatModel());
    List<RetrievedChunk> matches = request.chunks();
    Map<String, ApiModels.DocumentStatisticsEvidence> statistics = metadata.apply(request.workspaceId(), matches);
    String context = context(matches, statistics);
    List<ApiModels.SourceReference> sources = matches.stream()
        .map(match -> new ApiModels.SourceReference(
            match.documentId(), displayFilename(match.source()), match.chunk(), match.content(),
            statistics.get(match.documentId()), match.pageNumber()))
        .toList();
    String instruction = assistantPrompt.instruction(request.assistantMode(), request.workspaceId());
    String effectiveQuestion = instruction + request.question();
    String modelKey = request.chatModel() == null || request.chatModel().isBlank()
        ? chat.modelId() : request.chatModel();
    String answerCacheKey = queryCache.answerKey(request.workspaceId().toString(),
        modelKey + "\n" + effectiveQuestion, sources, context);
    var cachedAnswer = queryCache.answer(answerCacheKey);
    if (cachedAnswer.isPresent()) {
      ApiModels.QueryResponse cached = cachedAnswer.get();
      ApiModels.ExecutionMetadata cachedMetadata = cached.executionMetadata();
      ApiModels.ExecutionMetadata cacheHitMetadata = cachedMetadata == null
          ? new ApiModels.ExecutionMetadata(null, null, null, true)
          : new ApiModels.ExecutionMetadata(cachedMetadata.answerModelId(), cachedMetadata.plannerModelId(),
              cachedMetadata.groundingModelId(), true);
      return new GenerationResult(
          new ApiModels.QueryResponse(cached.answer(), cached.sources(), cacheHitMetadata),
          GenerationResult.Outcome.CACHED);
    }
    String answer = tracing.span("rag.answer", span -> {
      span.setAttribute("rag.model_role", "answer");
      span.setAttribute("rag.answer.source_count", sources.size());
      return selected.answer(effectiveQuestion, context, onDraft);
    });
    boolean grounded = tracing.span("rag.grounding", span -> {
      span.setAttribute("rag.grounding.source_count", sources.size());
      return groundingVerifier.isGrounded(request.question(), answer, context);
    });
    if (!grounded) {
      return new GenerationResult(
          new ApiModels.QueryResponse(UNGROUNDED_ANSWER, sources, executionMetadata(selected, false)),
          GenerationResult.Outcome.UNGROUNDED);
    }
    ApiModels.QueryResponse response =
        new ApiModels.QueryResponse(answer, sources, executionMetadata(selected, false));
    queryCache.cacheAnswer(answerCacheKey, response);
    return new GenerationResult(response, GenerationResult.Outcome.ANSWERED);
  }

  private ApiModels.ExecutionMetadata executionMetadata(ChatModel selected, boolean cacheHit) {
    return new ApiModels.ExecutionMetadata(modelId(selected.modelId()), null,
        modelId(groundingVerifier.modelId()), cacheHit);
  }

  private static String modelId(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static String displayFilename(String source) {
    int separator = source.lastIndexOf('/');
    return separator >= 0 ? source.substring(separator + 1) : source;
  }

  private static Map<String, ApiModels.DocumentStatisticsEvidence> loadStatistics(
      DocumentStatisticsStore store, UUID workspace, List<RetrievedChunk> chunks) {
    Collection<UUID> ids = chunks.stream().map(chunk -> UUID.fromString(chunk.documentId())).distinct().toList();
    Map<UUID, DocumentStatisticsStore.Statistics> stored = store.findAll(workspace, ids);
    if (stored.size() != ids.size()) {
      throw new IllegalStateException("A retrieved document is no longer available in the workspace");
    }
    Map<String, ApiModels.DocumentStatisticsEvidence> result = new LinkedHashMap<>();
    for (UUID id : ids) {
      DocumentStatisticsStore.Statistics value = stored.get(id);
      result.put(id.toString(), new ApiModels.DocumentStatisticsEvidence(value.characters(), value.letters(),
          value.words(), value.physicalPages(), value.detectedPictures(), value.detectedTables(), value.slideCount()));
    }
    return result;
  }

  private static String context(
      List<RetrievedChunk> matches, Map<String, ApiModels.DocumentStatisticsEvidence> statistics) {
    if (statistics.isEmpty()) {
      return matches.stream().map(RetrievedChunk::content).collect(Collectors.joining("\n", "", "\n"));
    }
    StringBuilder result = new StringBuilder();
    java.util.Set<String> described = new java.util.HashSet<>();
    for (RetrievedChunk chunk : matches) {
      result.append(chunk.content()).append("\nDocument ID: ").append(chunk.documentId()).append("\nFilename: ")
          .append(displayFilename(chunk.source()).replaceAll("[\\p{Cntrl}]", " ")).append('\n');
      if (chunk.pageNumber() != null) {
        result.append("Passage PDF page reported by converter: ").append(chunk.pageNumber()).append('\n');
      }
      ApiModels.DocumentStatisticsEvidence value = statistics.get(chunk.documentId());
      if (value != null && described.add(chunk.documentId())) {
        result.append("PDF pages reported by converter: ").append(known(value.physicalPages()))
            .append("; presentation slides reported by converter: ").append(known(value.slideCount()))
            .append("; detected pictures: ").append(known(value.detectedPictures()))
            .append("; detected tables: ").append(known(value.detectedTables()))
            .append("; extracted text characters: ").append(known(value.characters()))
            .append("; extracted text letters: ").append(known(value.letters()))
            .append("; extracted text words: ").append(known(value.words())).append('\n');
      }
      result.append('\n');
    }
    result.append("Document statistics above describe only the identified document. Unknown values are not zero "
        + "and must not be inferred. PDF pages and presentation slides are converter-reported; "
        + "picture and table counts are detections, "
        + "not guaranteed totals. Characters, letters and words count approved extracted text, including "
        + "OCR where available; OCR may be incomplete. Citation and quotation counts are unknown.\n");
    return result.toString();
  }

  private static String known(Number value) {
    return value == null ? "unknown" : value.toString();
  }
}
