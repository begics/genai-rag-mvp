package com.begics.rag.generation;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.cache.RagQueryCache;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.stereotype.Component;

import java.util.List;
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

  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry) {
    this.chat = chat;
    this.assistantPrompt = assistantPrompt;
    this.groundingVerifier = groundingVerifier;
    this.queryCache = queryCache;
    this.tracing = new TraceOperations(openTelemetry);
  }

  @Override
  public GenerationResult generate(GenerationRequest request, Consumer<String> onDraft) {
    List<RetrievedChunk> matches = request.chunks();
    String context = matches.stream()
        .map(RetrievedChunk::content)
        .collect(Collectors.joining("\n", "", "\n"));
    List<ApiModels.SourceReference> sources = matches.stream()
        .map(match -> new ApiModels.SourceReference(
            match.documentId(), displayFilename(match.source()), match.chunk(), match.content()))
        .toList();
    String instruction = assistantPrompt.instruction(request.assistantMode(), request.workspaceId());
    String effectiveQuestion = instruction + request.question();
    String answerCacheKey = queryCache.answerKey(request.workspaceId().toString(), effectiveQuestion, sources);
    var cachedAnswer = queryCache.answer(answerCacheKey);
    if (cachedAnswer.isPresent()) {
      return new GenerationResult(cachedAnswer.get(), GenerationResult.Outcome.CACHED);
    }
    String answer = tracing.span("rag.answer", span -> {
      span.setAttribute("rag.model_role", "answer");
      span.setAttribute("rag.answer.source_count", sources.size());
      return chat.answer(effectiveQuestion, context, onDraft);
    });
    boolean grounded = tracing.span("rag.grounding", span -> {
      span.setAttribute("rag.grounding.source_count", sources.size());
      return groundingVerifier.isGrounded(request.question(), answer, context);
    });
    if (!grounded) {
      return new GenerationResult(
          new ApiModels.QueryResponse(UNGROUNDED_ANSWER, sources), GenerationResult.Outcome.UNGROUNDED);
    }
    ApiModels.QueryResponse response = new ApiModels.QueryResponse(answer, sources);
    queryCache.cacheAnswer(answerCacheKey, response);
    return new GenerationResult(response, GenerationResult.Outcome.ANSWERED);
  }

  private static String displayFilename(String source) {
    int separator = source.lastIndexOf('/');
    return separator >= 0 ? source.substring(separator + 1) : source;
  }
}
