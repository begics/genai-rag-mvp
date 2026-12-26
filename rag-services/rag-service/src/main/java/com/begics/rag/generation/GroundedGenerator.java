package com.begics.rag.generation;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.ablation.AblationSettings;
import com.begics.rag.store.DocumentStatisticsStore;
import com.begics.rag.store.QueryDiagnosticsStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
* Builds the mode/workspace instruction and context prompt, calls the chat model, verifies grounding and caches verified answers.
*/
@Component
public class GroundedGenerator implements Generator {
  private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(GroundedGenerator.class);
  static final String UNGROUNDED_ANSWER =
      "I could not verify that the retrieved evidence supports a reliable answer.";
  /** Passages are numbered in the order of the returned sources, so the page can link each marker to its source. */
  public static final String CITATION_RULE = "\nThe passages above are numbered. When a sentence relies on a passage, end "
      + "that sentence with the passage number in square brackets, for example [2], or [1][3] for several. Use only "
      + "these numbers and never cite anything else.\n";

  private final ChatModel chat;
  private final GroundingVerifier groundingVerifier;
  private final RagQueryCache queryCache;
  private final AssistantPrompt assistantPrompt;
  private final TraceOperations tracing;
  private final BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata;
  private final Consumer<Diagnostic> diagnostics;
  private final MeterRegistry meters;
  private final boolean groundingRetry;
  private final String retryInstruction;
  /** Check the draft against its cited passages first, and against all of them only when that is not enough. */
  private final boolean citedFirst;
  /** Put before the instruction when a rejected draft is answered once more. */
  static final String STRICT_RETRY = "Your previous answer contained statements the numbered passages do not support. "
      + "Answer again using only facts the passages state, with their citations; leave out anything they do not say, "
      + "and say plainly what they do not cover.\n";
  /** The retry-prompt variant of the ablation (arm R): supporting quotes first, then the answer from them only. */
  static final String QUOTE_FIRST_RETRY = "Your previous answer contained statements the numbered passages do not "
      + "support. Answer again in two steps. First copy, word for word, the sentences from the numbered passages that "
      + "answer the question, each with its citation. Then answer using only those sentences. If no sentence answers "
      + "the question, say that the passages do not cover it.\n";

  record Diagnostic(int schemaVersion, UUID id, String traceId, UUID workspaceId, String question,
            String effectiveQuestion, String context, List<RetrievedChunk> retrievedChunks,
            String draft, ApiModels.QueryResponse response, String verification, String errorType,
            String answerModelId, String groundingModelId, Long answerDurationMs, Long groundingDurationMs,
            Long searchDurationMs, Long rerankDurationMs, Long plannerDurationMs, String plannerModelId) {
  }

  private record GenerationDecision(
      GenerationResult result, String draft, String verification,
      Long answerDurationMs, Long groundingDurationMs) {
  }

  private static final class GenerationAttempt {
    private String draft;
    private Long answerDurationMs;
    private Long groundingDurationMs;
  }

  @Autowired
  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry, DocumentStatisticsStore statistics,
      QueryDiagnosticsStore diagnostics, tools.jackson.databind.ObjectMapper mapper, MeterRegistry meters,
      AblationSettings ablation,
      @org.springframework.beans.factory.annotation.Value("${rag.generation.grounding-retry:true}") boolean groundingRetry,
      @org.springframework.beans.factory.annotation.Value("${rag.generation.grounding-cited-first:false}") boolean citedFirst) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry,
        (workspace, chunks) -> loadStatistics(statistics, workspace, chunks),
        record -> diagnostics.save(record.id(), record.workspaceId(), record.traceId(),
            mapper.writeValueAsString(record)), meters, ablation.groundingRetryEnabled(groundingRetry),
        ablation.quoteFirstRetry() ? QUOTE_FIRST_RETRY : STRICT_RETRY, citedFirst);
  }

  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry, DocumentStatisticsStore statistics) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry,
        (workspace, chunks) -> loadStatistics(statistics, workspace, chunks), null);
  }

  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry, DocumentStatisticsStore statistics,
      QueryDiagnosticsStore diagnostics, tools.jackson.databind.ObjectMapper mapper, MeterRegistry meters,
      boolean groundingRetry) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry,
        (workspace, chunks) -> loadStatistics(statistics, workspace, chunks),
        record -> diagnostics.save(record.id(), record.workspaceId(), record.traceId(), mapper.writeValueAsString(record)),
        meters, groundingRetry);
  }

  /**
  * Constructs a generator without persisted metadata for isolated callers.
  */
  public GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry, (workspace, chunks) -> Map.of());
  }

  GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry,
      BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry, metadata, null);
  }

  GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry,
      BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata,
      Consumer<Diagnostic> diagnostics) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry, metadata, diagnostics,
        new SimpleMeterRegistry());
  }

  GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry,
      BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata,
      Consumer<Diagnostic> diagnostics, MeterRegistry meters) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry, metadata, diagnostics, meters, false);
  }

  GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry,
      BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata,
      Consumer<Diagnostic> diagnostics, MeterRegistry meters, boolean groundingRetry) {
    this(chat, groundingVerifier, queryCache, assistantPrompt, openTelemetry, metadata, diagnostics, meters,
        groundingRetry, STRICT_RETRY, false);
  }

  GroundedGenerator(
      ChatModel chat, GroundingVerifier groundingVerifier, RagQueryCache queryCache,
      AssistantPrompt assistantPrompt, OpenTelemetry openTelemetry,
      BiFunction<UUID, List<RetrievedChunk>, Map<String, ApiModels.DocumentStatisticsEvidence>> metadata,
      Consumer<Diagnostic> diagnostics, MeterRegistry meters, boolean groundingRetry, String retryInstruction,
      boolean citedFirst) {
    this.citedFirst = citedFirst;
    this.groundingRetry = groundingRetry;
    this.retryInstruction = retryInstruction;
    this.meters = meters;
    this.chat = chat;
    this.assistantPrompt = assistantPrompt;
    this.groundingVerifier = groundingVerifier;
    this.queryCache = queryCache;
    this.tracing = new TraceOperations(openTelemetry);
    this.metadata = metadata;
    this.diagnostics = diagnostics;
  }

  @Override
  public GenerationResult generate(GenerationRequest request, Consumer<String> onDraft) {
    Map<String, ApiModels.DocumentStatisticsEvidence> statistics =
        timed("statistics", () -> metadata.apply(request.workspaceId(), request.chunks()));
    // Passages of a document deleted since retrieval are left out (see loadStatistics).
    List<RetrievedChunk> matches = request.chunks().stream()
        .filter(chunk -> !statistics.containsKey(chunk.documentId()) || statistics.get(chunk.documentId()) != null)
        .toList();
    if (matches.size() < request.chunks().size()) {
      // Deleted since retrieval, or (a retrieval bug) not in this workspace: either way never sent to the model.
      meters.counter("rag.generation.missing_documents").increment(request.chunks().size() - matches.size());
      LOG.warn("Left out {} retrieved passage(s) whose document is not in workspace {}",
          request.chunks().size() - matches.size(), request.workspaceId());
    }
    if (matches.isEmpty() && !request.chunks().isEmpty()) {
      return new GenerationResult(new ApiModels.QueryResponse(UNGROUNDED_ANSWER, List.of(),
          executionMetadata(chat, false, null, null, "NOT_SUPPORTED")), GenerationResult.Outcome.UNGROUNDED);
    }
    long promptStarted = System.nanoTime();
    String context = context(matches, statistics);
    List<ApiModels.SourceReference> sources = matches.stream()
        .map(match -> new ApiModels.SourceReference(
            match.documentId(), displayFilename(match.source()), match.chunk(), match.content(),
            statistics.get(match.documentId()), match.pageNumber()))
        .toList();
    String instruction = assistantPrompt.instruction(
        request.assistantMode(), request.workspaceId(), request.promptVersion());
    String effectiveQuestion = instruction + request.question();
    String traceId = Span.current().getSpanContext().isValid()
        ? Span.current().getSpanContext().getTraceId() : null;
    UUID diagnosticId = diagnostics == null ? null : UUID.randomUUID();
    if (diagnosticId != null) Span.current().setAttribute("rag.diagnostic.id", diagnosticId.toString());
    // The retry setting decides which answer is accepted, so it is part of the key (ablation arms share a cache).
    String retryMode = groundingRetry ? Integer.toHexString(retryInstruction.hashCode()) : "no-retry";
    if (citedFirst) retryMode += "+cited-first";
    String answerCacheKey = queryCache.answerKey(request.workspaceId().toString(),
        chat.modelId() + "\n" + groundingVerifier.modelId() + "\n" + retryMode + "\n" + effectiveQuestion,
        sources, context);
    recordStage("prompt", System.nanoTime() - promptStarted);
    // Regenerate asks for a new answer: the cache is skipped for the lookup, and the new answer replaces the old one.
    var cachedAnswer = request.noCache() ? java.util.Optional.<ApiModels.QueryResponse>empty()
        : timed("answer_cache", () -> queryCache.answer(request.workspaceId().toString(), answerCacheKey));
    if (cachedAnswer.isPresent()) {
      ApiModels.QueryResponse cached = cachedAnswer.get();
      ApiModels.ExecutionMetadata cachedMetadata = cached.executionMetadata();
      // Keep what is known about the cached answer (models, whether it needed the retry); only the cache hit,
      // this request's diagnostic and trace, and the REUSED grounding are new.
      ApiModels.ExecutionMetadata cacheHitMetadata = cachedMetadata == null
          ? new ApiModels.ExecutionMetadata(null, null, null, true, diagnosticId, traceId, "REUSED")
          : new ApiModels.ExecutionMetadata(cachedMetadata.answerModelId(), cachedMetadata.plannerModelId(),
          cachedMetadata.groundingModelId(), true, diagnosticId, traceId, "REUSED", cachedMetadata.retrieval(),
          cachedMetadata.standaloneQuestion(), cachedMetadata.groundingRetry(), cachedMetadata.preset());
      ApiModels.QueryResponse response =
          new ApiModels.QueryResponse(cached.answer(), cached.sources(), cacheHitMetadata);
      GenerationDecision decision = new GenerationDecision(
          new GenerationResult(response, GenerationResult.Outcome.CACHED),
          null, "CACHE_HIT_NO_NEW_VERIFICATION", null, null);
      recordDecision(diagnosticId, traceId, request, effectiveQuestion, context, decision);
      return decision.result();
    }
    GenerationAttempt attempt = new GenerationAttempt();
    try {
      GenerationDecision decision = decideFreshAnswer(
          request, onDraft, sources, context, effectiveQuestion, diagnosticId, traceId, attempt,
          citedFirst ? cited -> context(matches, statistics, cited) : null);
      if (decision.result().outcome() == GenerationResult.Outcome.ANSWERED) {
        queryCache.cacheAnswer(request.workspaceId().toString(), answerCacheKey, decision.result().response());
      }
      recordDecision(diagnosticId, traceId, request, effectiveQuestion, context, decision);
      return decision.result();
    } catch (RuntimeException | Error failure) {
      try {
        recordDiagnostic(diagnosticId, traceId, request, effectiveQuestion, context,
            attempt.draft, null, "ERROR", failure.getClass().getName(), chat,
            attempt.answerDurationMs, attempt.groundingDurationMs);
      } catch (RuntimeException recordingFailure) {
        failure.addSuppressed(recordingFailure);
      }
      throw failure;
    }
  }

  // Bounded stage names only: statistics, prompt, answer_cache, answer, grounding. Together with
  // rag.query.duration and the retrieval stages these split a query without reading traces.
  private <T> T timed(String stage, Supplier<T> action) {
    long started = System.nanoTime();
    try {
      return action.get();
    } finally {
      recordStage(stage, System.nanoTime() - started);
    }
  }

  private void recordStage(String stage, long nanos) {
    Timer.builder("rag.query.stage.duration")
        .description("Duration of one RAG query stage")
        .tag("stage", stage)
        .publishPercentileHistogram()
        .register(meters)
        .record(nanos, java.util.concurrent.TimeUnit.NANOSECONDS);
  }

  private GenerationDecision decideFreshAnswer(
      GenerationRequest request, Consumer<String> onDraft, List<ApiModels.SourceReference> sources,
      String context, String effectiveQuestion, UUID diagnosticId, String traceId, GenerationAttempt attempt,
      Function<Set<Integer>, String> citedContext) {
    String answer;
    long answerStarted = System.nanoTime();
    try {
      answer = tracing.span("rag.answer", span -> {
        span.setAttribute("rag.model_role", "answer");
        span.setAttribute("rag.answer.model", chat.modelId());
        span.setAttribute("rag.answer.source_count", sources.size());
        // Model output cannot carry hidden characters to the reader, in the draft or the answer.
        return com.begics.rag.domain.InvisibleText.strip(chat.answer(effectiveQuestion, context,
            onDraft == null ? null : piece -> onDraft.accept(com.begics.rag.domain.InvisibleText.strip(piece))));
      });
    } finally {
      long answerNanos = System.nanoTime() - answerStarted;
      recordStage("answer", answerNanos);
      attempt.answerDurationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(answerNanos);
    }
    attempt.draft = answer;
    long groundingStarted = System.nanoTime();
    boolean grounded;
    try {
      grounded = tracing.span("rag.grounding", span -> {
        span.setAttribute("rag.grounding.source_count", sources.size());
        span.setAttribute("rag.grounding.model", groundingVerifier.modelId());
        boolean verdict = isGrounded(request.question(), answer, context, sources.size(), citedContext);
        span.setAttribute("rag.grounding.accepted", verdict);
        return verdict;
      });
    } finally {
      long groundingNanos = System.nanoTime() - groundingStarted;
      recordStage("grounding", groundingNanos);
      attempt.groundingDurationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(groundingNanos);
    }
    String retryOutcome = null;
    if (!grounded && groundingRetry) {
      // One more answer with a stricter instruction; its draft is not streamed, the first one already was.
      String retryAnswer = com.begics.rag.domain.InvisibleText.strip(
          timedAnswer(retryInstruction + effectiveQuestion, context, sources.size(), attempt));
      boolean retryGrounded = timedGrounding(
          request.question(), retryAnswer, context, sources.size(), attempt, citedContext);
      meters.counter("rag.grounding.retries", "outcome", retryGrounded ? "accepted" : "rejected").increment();
      retryOutcome = retryGrounded ? "ACCEPTED" : "REJECTED";
      if (retryGrounded) {
        attempt.draft = retryAnswer;
        ApiModels.QueryResponse response = new ApiModels.QueryResponse(retryAnswer, sources,
            executionMetadata(chat, false, diagnosticId, traceId, "SUPPORTED").withGroundingRetry(retryOutcome));
        return new GenerationDecision(new GenerationResult(response, GenerationResult.Outcome.ANSWERED),
            retryAnswer, "ACCEPTED_AFTER_RETRY_NOT_PROOF_OF_CORRECTNESS", attempt.answerDurationMs,
            attempt.groundingDurationMs);
      }
    }
    if (!grounded) {
      ApiModels.QueryResponse response = new ApiModels.QueryResponse(UNGROUNDED_ANSWER, sources,
          executionMetadata(chat, false, diagnosticId, traceId, "NOT_SUPPORTED").withGroundingRetry(retryOutcome));
      return new GenerationDecision(new GenerationResult(response, GenerationResult.Outcome.UNGROUNDED),
          answer, "REJECTED", attempt.answerDurationMs, attempt.groundingDurationMs);
    }
    ApiModels.QueryResponse response =
        new ApiModels.QueryResponse(answer, sources, executionMetadata(chat, false, diagnosticId, traceId, "SUPPORTED"));
    return new GenerationDecision(new GenerationResult(response, GenerationResult.Outcome.ANSWERED),
        answer, "ACCEPTED_NOT_PROOF_OF_CORRECTNESS", attempt.answerDurationMs, attempt.groundingDurationMs);
  }

  /** Only questions about versions retrieve replaced documents; the model must not take one for the current rule. */
  static final String REPLACED_NOTE =
      "Library note: this passage is from an older version that a newer document has replaced; it is no longer current.";
  private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,3})]");

  /** The passage numbers a draft cites, leaving out numbers that do not exist. */
  static Set<Integer> citedPassages(String answer, int passages) {
    Set<Integer> cited = new TreeSet<>();
    CITATION.matcher(answer).results().map(match -> Integer.parseInt(match.group(1)))
        .filter(number -> number >= 1 && number <= passages).forEach(cited::add);
    return cited;
  }

  /**
   * What the cited passages support, all passages support too, so an acceptance needs no second look. A rejection does:
   * a sentence without a citation may rest on a passage the draft did not name.
   */
  private boolean isGrounded(String question, String answer, String context, int passages,
                             Function<Set<Integer>, String> citedContext) {
    if (citedContext != null) {
      Set<Integer> cited = citedPassages(answer, passages);
      if (!cited.isEmpty() && cited.size() < passages) {
        boolean enough = groundingVerifier.isGrounded(question, answer, citedContext.apply(cited));
        meters.counter("rag.grounding.cited_first", "outcome", enough ? "enough" : "checked_all").increment();
        if (enough) return true;
      }
    }
    return groundingVerifier.isGrounded(question, answer, context);
  }

  /** The retry's answer call; its time is added to the answer stage. */
  private String timedAnswer(String question, String context, int sourceCount, GenerationAttempt attempt) {
    long started = System.nanoTime();
    try {
      return tracing.span("rag.answer.retry", span -> {
        span.setAttribute("rag.model_role", "answer");
        span.setAttribute("rag.answer.source_count", sourceCount);
        return chat.answer(question, context, ignored -> { });
      });
    } finally {
      long nanos = System.nanoTime() - started;
      recordStage("answer", nanos);
      attempt.answerDurationMs += java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(nanos);
    }
  }

  private boolean timedGrounding(String question, String answer, String context, int sourceCount,
                                 GenerationAttempt attempt, Function<Set<Integer>, String> citedContext) {
    long started = System.nanoTime();
    try {
      return tracing.span("rag.grounding.retry", span -> {
        span.setAttribute("rag.grounding.source_count", sourceCount);
        boolean verdict = isGrounded(question, answer, context, sourceCount, citedContext);
        span.setAttribute("rag.grounding.accepted", verdict);
        return verdict;
      });
    } finally {
      long nanos = System.nanoTime() - started;
      recordStage("grounding", nanos);
      attempt.groundingDurationMs += java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(nanos);
    }
  }

  /**
   * Best effort: the answer is already decided (and cached), so a failed diagnostics write is counted and logged
   * instead of failing the request. The response then names a diagnostic that was not stored.
   */
  private void recordDecision(
      UUID diagnosticId, String traceId, GenerationRequest request, String effectiveQuestion,
      String context, GenerationDecision decision) {
    try {
      recordDiagnostic(diagnosticId, traceId, request, effectiveQuestion, context, decision.draft(),
          decision.result().response(), decision.verification(), null, chat,
          decision.answerDurationMs(), decision.groundingDurationMs());
    } catch (RuntimeException failure) {
      meters.counter("rag.diagnostics.failures").increment();
      LOG.warn("Query diagnostic {} was not recorded ({})", diagnosticId, failure.getClass().getSimpleName(), failure);
    }
  }

  private void recordDiagnostic(UUID id, String traceId, GenerationRequest request,
                 String effectiveQuestion, String context, String draft, ApiModels.QueryResponse response,
                 String verification, String errorType, ChatModel selected, Long answerDurationMs,
                 Long groundingDurationMs) {
    if (diagnostics != null) {
      diagnostics.accept(new Diagnostic(3, id, traceId, request.workspaceId(), request.question(),
          effectiveQuestion, context, request.chunks(), draft, response, verification, errorType,
          modelId(selected.modelId()), modelId(groundingVerifier.modelId()), answerDurationMs, groundingDurationMs,
          request.searchDurationMs(), request.rerankDurationMs(),
          QueryDiagnosticContext.currentPlannerDurationMs(), QueryDiagnosticContext.currentPlannerModelId()));
      QueryDiagnosticContext.recorded(id);
    }
  }

  private ApiModels.ExecutionMetadata executionMetadata(
      ChatModel selected, boolean cacheHit, UUID diagnosticId, String traceId, String grounding) {
    return new ApiModels.ExecutionMetadata(modelId(selected.modelId()), null,
        modelId(groundingVerifier.modelId()), cacheHit, diagnosticId, traceId, grounding);
  }

  private static String modelId(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static String displayFilename(String source) {
    int separator = source.lastIndexOf('/');
    return separator >= 0 ? source.substring(separator + 1) : source;
  }

  /**
   * Statistics per retrieved document. A document deleted since retrieval maps to {@code null}, so
   * {@link #generate} can leave its passages out instead of failing the query.
   */
  static Map<String, ApiModels.DocumentStatisticsEvidence> loadStatistics(
      DocumentStatisticsStore store, UUID workspace, List<RetrievedChunk> chunks) {
    Collection<UUID> ids = chunks.stream().map(chunk -> UUID.fromString(chunk.documentId())).distinct().toList();
    Map<UUID, DocumentStatisticsStore.Statistics> stored = store.findAll(workspace, ids);
    Map<String, ApiModels.DocumentStatisticsEvidence> result = new LinkedHashMap<>();
    for (UUID id : ids) {
      DocumentStatisticsStore.Statistics value = stored.get(id);
      if (value == null) {
        result.put(id.toString(), null);
        continue;
      }
      result.put(id.toString(), new ApiModels.DocumentStatisticsEvidence(value.characters(), value.letters(),
          value.words(), value.physicalPages(), value.detectedPictures(), value.detectedTables(), value.slideCount()));
    }
    return result;
  }

  /** A passage for the model, without hidden characters; also covers documents indexed before they were removed. */
  private static String passage(RetrievedChunk chunk) {
    String text = com.begics.rag.domain.InvisibleText.strip(chunk.contextContent());
    return chunk.replaced() ? text + "\n" + REPLACED_NOTE : text;
  }

  private static String context(
      List<RetrievedChunk> matches, Map<String, ApiModels.DocumentStatisticsEvidence> statistics) {
    return context(matches, statistics, null);
  }

  /** {@code only}: the passages to include, under their own numbers; null for all. */
  private static String context(
      List<RetrievedChunk> matches, Map<String, ApiModels.DocumentStatisticsEvidence> statistics, Set<Integer> only) {
    if (statistics.isEmpty()) {
      StringBuilder plain = new StringBuilder();
      for (int i = 0; i < matches.size(); i++) {
        if (only != null && !only.contains(i + 1)) continue;
        plain.append('[').append(i + 1).append("] ").append(passage(matches.get(i))).append('\n');
      }
      return plain.append(CITATION_RULE).toString();
    }
    StringBuilder result = new StringBuilder();
    java.util.Set<String> described = new java.util.HashSet<>();
    int number = 0;
    for (RetrievedChunk chunk : matches) {
      number++;
      if (only != null && !only.contains(number)) continue;
      result.append('[').append(number).append("] ").append(passage(chunk)).append("\nDocument ID: ").append(chunk.documentId()).append("\nFilename: ")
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
    return result.append(CITATION_RULE).toString();
  }

  private static String known(Number value) {
    return value == null ? "unknown" : value.toString();
  }
}
