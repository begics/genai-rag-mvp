package com.begics.rag.contract;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ApiModels {
  private ApiModels() {}
  public record IngestRequest(@NotBlank @Size(max = 2_500_000) String text,
                              @NotBlank @Size(max = 500) String source) {}
  public record S3IngestRequest(@NotBlank @Size(max = 500) String key) {}
  public record IngestResponse(String documentId, int chunks) {}
  public record ReindexResponse(int chunksEmbedded) {}
  public record IndexingJobResponse(
      UUID id, String source, String status, String stage, int chunks, String errorMessage, String jobType,
      String reviewFindings, Instant screenedAt,
      String submittedBy, String uploadedBy, Instant uploadedAt, String reviewedBy, Instant reviewedAt,
      String indexedDocumentId, Instant indexedAt, int attemptCount, Instant nextAttemptAt,
      Integer progressDone, Integer progressTotal, Long stageElapsedMillis) {
    /** Without step progress: the form every caller used before progress was reported. */
    public IndexingJobResponse(
        UUID id, String source, String status, String stage, int chunks, String errorMessage, String jobType,
        String reviewFindings, Instant screenedAt,
        String submittedBy, String uploadedBy, Instant uploadedAt, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt, int attemptCount, Instant nextAttemptAt) {
      this(id, source, status, stage, chunks, errorMessage, jobType, reviewFindings, screenedAt,
          submittedBy, uploadedBy, uploadedAt, reviewedBy, reviewedAt, indexedDocumentId, indexedAt,
          attemptCount, nextAttemptAt, null, null, null);
    }

    public IndexingJobResponse(
        UUID id, String source, String status, String stage, int chunks, String errorMessage, String jobType,
        String reviewFindings, Instant screenedAt,
        String submittedBy, String uploadedBy, Instant uploadedAt, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt) {
      this(id, source, status, stage, chunks, errorMessage, jobType, reviewFindings, screenedAt,
          submittedBy, uploadedBy, uploadedAt, reviewedBy, reviewedAt, indexedDocumentId, indexedAt, 0, null);
    }

    public IndexingJobResponse(
        UUID id, String source, String status, String stage, int chunks, String errorMessage, String jobType) {
      this(id, source, status, stage, chunks, errorMessage, jobType, "[]",
          null, null, null, null, null, null, null, null, 0, null);
    }
  }
  /** {@code duplicateOf}: set when the same file is already in the workspace; it names that file, and nothing new was stored. */
  public record UploadResponse(String key, String filename, String contentType, long sizeBytes,
                               boolean indexable, String duplicateOf) {
    public UploadResponse(String key, String filename, String contentType, long sizeBytes, boolean indexable) {
      this(key, filename, contentType, sizeBytes, indexable, null);
    }
  }
  public record ArxivImportRequest(@NotBlank @Size(max = 200) String arxivId) {}
  public record DoiImportRequest(@NotBlank @Size(max = 400) String doi) {}
  /** A text found by catalog search: the catalog ({@code GUTENBERG}, {@code EUR_LEX} …) and its identifier there. */
  public record CatalogTextImportRequest(@NotBlank @Size(max = 40) String source, @NotBlank @Size(max = 100) String id) {}
  /** One earlier turn of the current chat, sent by the browser so a follow-up question can be understood. */
  public record ConversationTurn(@NotBlank @Size(max = 2_000) String question, @Size(max = 2_000) String answer) {
    public ConversationTurn {
      question = com.begics.rag.domain.InvisibleText.strip(question);
      answer = com.begics.rag.domain.InvisibleText.strip(answer);
    }
  }

  /**
   * {@code history}: up to three earlier turns of the chat, oldest first; with them a follow-up question is rewritten
   * into a standalone one before searching. {@code noCache}: answer anew instead of reusing an earlier answer.
   */
  public record QueryRequest(@NotBlank @Size(max = 10_000) String question,
                             @Size(max = 500) String source,
                             @Size(max = 20) String documentType,
                             @Size(max = 20) String assistantMode,
                             @Size(max = 200) String promptVersion,
                             @Size(max = 3) List<@Valid ConversationTurn> history,
                             Boolean noCache,
                             @Size(max = 10) List<@Size(max = 500) String> sources,
                             @Size(max = 10) String preset) {
    /** Invisible characters that could hide instructions are removed before anything reads the question. */
    public QueryRequest {
      question = com.begics.rag.domain.InvisibleText.strip(question);
    }
    public QueryRequest(String question, String source, String documentType, String assistantMode,
                        String promptVersion, List<ConversationTurn> history, Boolean noCache) {
      this(question, source, documentType, assistantMode, promptVersion, history, noCache, null, null);
    }
    public QueryRequest(String question, String source, String documentType, String assistantMode,
                        String promptVersion) {
      this(question, source, documentType, assistantMode, promptVersion, null, null);
    }
    public QueryRequest(String question, String source, String documentType, String assistantMode) {
      this(question, source, documentType, assistantMode, null);
    }
    public QueryRequest(String question) {
      this(question, null, null, null, null);
    }
    public QueryRequest(String question, String source, String documentType) {
      this(question, source, documentType, null, null);
    }
  }
  public record DocumentStatisticsEvidence(Long characters, Long letters, Long words, Integer physicalPages,
                                           Integer detectedPictures, Integer detectedTables, Integer slideCount) {}
  public record SourceReference(String documentId, String source, int chunk, String excerpt,
                                DocumentStatisticsEvidence statistics, Integer pageNumber) {
    public SourceReference(String documentId, String source, int chunk, String excerpt,
                           DocumentStatisticsEvidence statistics) {
      this(documentId, source, chunk, excerpt, statistics, null);
    }
    public SourceReference(String documentId, String source, int chunk, String excerpt) {
      this(documentId, source, chunk, excerpt, null, null);
    }
    public SourceReference(String documentId, String source, int chunk) {
      this(documentId, source, chunk, "", null, null);
    }
  }
  /**
   * {@code grounding}: {@code SUPPORTED} when the answer was checked against the passages and accepted now,
   * {@code NOT_SUPPORTED} when the check withheld it, {@code REUSED} for an earlier checked answer; null if unknown.
   * {@code groundingRetry}: null when the first answer was accepted or no retry was allowed; {@code ACCEPTED} or
   * {@code REJECTED} when the check rejected the first answer and a stricter second answer was checked.
   * {@code preset}: the answer preset this question ran with ({@code FAST}, {@code BALANCED} or {@code DEEP}), whether
   * requested or chosen by the difficulty router; null if unknown.
   */
  public record ExecutionMetadata(
      String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
      UUID diagnosticId, String traceId, String grounding, RetrievalCheck retrieval, String standaloneQuestion,
      String groundingRetry, String preset) {
    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
        UUID diagnosticId, String traceId, String grounding, RetrievalCheck retrieval, String standaloneQuestion,
        String groundingRetry) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId, traceId, grounding,
          retrieval, standaloneQuestion, groundingRetry, null);
    }

    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
        UUID diagnosticId, String traceId, String grounding, RetrievalCheck retrieval, String standaloneQuestion) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId, traceId, grounding,
          retrieval, standaloneQuestion, null);
    }

    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
        UUID diagnosticId, String traceId, String grounding, RetrievalCheck retrieval) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId, traceId, grounding,
          retrieval, null);
    }

    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
        UUID diagnosticId, String traceId, String grounding) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId, traceId, grounding, null);
    }

    public ExecutionMetadata withRetrieval(RetrievalCheck check) {
      return new ExecutionMetadata(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId,
          traceId, grounding, check, standaloneQuestion, groundingRetry, preset);
    }

    /** The question as it was searched and answered, when a follow-up was rewritten into a standalone question. */
    public ExecutionMetadata withStandaloneQuestion(String question) {
      return new ExecutionMetadata(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId,
          traceId, grounding, retrieval, question, groundingRetry, preset);
    }

    /** The answer preset the question ran with. */
    public ExecutionMetadata withPreset(String answerPreset) {
      return new ExecutionMetadata(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId,
          traceId, grounding, retrieval, standaloneQuestion, groundingRetry, answerPreset);
    }

    /** The outcome of the stricter second answer after the grounding check rejected the first one. */
    public ExecutionMetadata withGroundingRetry(String outcome) {
      return new ExecutionMetadata(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId,
          traceId, grounding, retrieval, standaloneQuestion, outcome, preset);
    }

    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
        UUID diagnosticId, String traceId) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, diagnosticId, traceId, null);
    }

    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, null, null);
    }
  }
  /**
   * The check of the retrieved evidence before an answer was written (corrective retrieval). {@code verdict}:
   * {@code CORRECT}, {@code AMBIGUOUS}, {@code INCORRECT}, or {@code UNCHECKED} when no check could run;
   * {@code firstVerdict} is the verdict before a second search. {@code missing} is model-written text (show as
   * text only). {@code suggestions} lists papers outside the workspace that may cover the question; nothing is
   * answered from them.
   */
  public record RetrievalCheck(String verdict, String firstVerdict, boolean searchedAgain,
                               List<String> rewrittenQueries, String missing, Double topScore,
                               List<PaperSuggestion> suggestions, Double firstTopScore) {
    public RetrievalCheck {
      rewrittenQueries = rewrittenQueries == null ? List.of() : List.copyOf(rewrittenQueries);
      suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
    }

    public RetrievalCheck(String verdict, String firstVerdict, boolean searchedAgain, List<String> rewrittenQueries,
        String missing, Double topScore, List<PaperSuggestion> suggestions) {
      this(verdict, firstVerdict, searchedAgain, rewrittenQueries, missing, topScore, suggestions, topScore);
    }

    public RetrievalCheck withSuggestions(List<PaperSuggestion> papers) {
      return new RetrievalCheck(verdict, firstVerdict, searchedAgain, rewrittenQueries, missing, topScore, papers,
          firstTopScore);
    }
  }
  /** An arXiv paper that may cover a question the workspace does not; importing it goes through the paper import. */
  public record PaperSuggestion(String arxivId, String title, List<String> authors, Integer year) {
    public PaperSuggestion {
      authors = authors == null ? List.of() : List.copyOf(authors);
    }
  }
  public record QueryResponse(
      String answer, List<SourceReference> sources, ExecutionMetadata executionMetadata) {
    public QueryResponse(String answer, List<SourceReference> sources) {
      this(answer, sources, null);
    }
  }
  public record AgentQueryRequest(
      @NotBlank @Size(max = 10_000) String question,
      @Size(max = 500) String source,
      @Size(max = 20) String documentType,
      @Size(max = 20) String assistantMode,
      @Size(max = 3) List<@Valid ConversationTurn> history,
      Boolean noCache,
      @Size(max = 10) List<@Size(max = 500) String> sources,
      @Size(max = 10) String preset) {
    public AgentQueryRequest {
      question = com.begics.rag.domain.InvisibleText.strip(question);
    }
    public AgentQueryRequest(String question, String source, String documentType, String assistantMode,
                             List<ConversationTurn> history, Boolean noCache) {
      this(question, source, documentType, assistantMode, history, noCache, null, null);
    }
    public AgentQueryRequest(String question, String source, String documentType, String assistantMode) {
      this(question, source, documentType, assistantMode, null, null);
    }
  }
  public record AgentStepResponse(
      String tool, String status, String title, String detail, long durationMillis) {}
  public record AgentQueryResponse(
      String answer, List<SourceReference> sources, List<AgentStepResponse> steps,
      int maxSteps, ExecutionMetadata executionMetadata) {
    public AgentQueryResponse(
        String answer, List<SourceReference> sources, List<AgentStepResponse> steps,
        int maxSteps) {
      this(answer, sources, steps, maxSteps, null);
    }
  }
  public record DocumentContentResponse(String documentId, String filename, String text, int matchOffset) {}
  public record AnswerFeedbackRequest(
      @NotBlank @Size(max = 10_000) String question,
      @NotBlank @Size(max = 50_000) String answer,
      boolean helpful,
      @Size(max = 2_000) String comment,
      @Size(max = 50) List<@Size(max = 500) String> sourceIds,
      UUID diagnosticId) {
    public AnswerFeedbackRequest(String question, String answer, boolean helpful,
        String comment, List<String> sourceIds) {
      this(question, answer, helpful, comment, sourceIds, null);
    }
  }
  public record AnswerFeedbackSummaryResponse(
      long totalResponses, long helpfulResponses, long unhelpfulResponses, double helpfulRatePercent) {}
  public record WorkspaceRequest(@NotBlank @Size(max = 120) String name) {}
  /** {@code replacedBy}: the newer version this document was marked as replaced by; replaced ones are not searched. */
  public record IndexedDocumentResponse(String id, String source, int chunks, String replacedBy) {
    public IndexedDocumentResponse(String id, String source, int chunks) {
      this(id, source, chunks, null);
    }
  }
  /** The newer version that replaces a document, or null to make the document current again. */
  public record ReplacedByRequest(UUID documentId) {}
  public record PipelineInfoResponse(
      String provider, String embeddingService, String embeddingModel, int embeddingDimensions,
      String rerankService, String rerankModel, String chatService, String chatModel,
      String agentPlanner, String agentTools, int maxAgentSearches,
      Integer chatContextTokens, Integer agentPlannerContextTokens, String transcriptionService,
      List<PipelineStage> stages) {}
  public record PipelineStage(String name, String packageName, List<String> components) {}
  public record StorageFileResponse(
      String key, String filename, long sizeBytes, boolean indexed, boolean indexable, int chunks,
      long indexedBytes, String status, String stage, String errorMessage) {}
  /** Where an imported paper came from, as its source reported it; untrusted text, shown as text only. */
  public record PaperSourceResponse(
      String key, String type, String externalId, String title, String authors, Integer publishedYear,
      String license, String url) {}
  /** {@code paperSources} lists only the files that were imported from arXiv or Unpaywall, so ordinary files add nothing. */
  public record StorageUsageResponse(
      long s3UsedBytes, long s3LimitBytes, long indexUsedBytes, long indexLimitBytes,
      List<StorageFileResponse> files, List<PaperSourceResponse> paperSources) {
    public StorageUsageResponse(long s3UsedBytes, long s3LimitBytes, long indexUsedBytes, long indexLimitBytes,
        List<StorageFileResponse> files) {
      this(s3UsedBytes, s3LimitBytes, indexUsedBytes, indexLimitBytes, files, List.of());
    }
  }

  public record SelfImprovementCycleResponse(
      int classified, java.util.Map<String, Integer> failureModes, int gapsRecorded, UUID retrievalRecommendationId) {}
  public record KnowledgeGapResponse(String topic, String representativeQuestion, int unhelpfulCount) {}
  public record RetrievalConfigResponse(int maxResults, int candidateResults) {}
  public record RetrievalConfigRequest(
      @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(20) int maxResults,
      @jakarta.validation.constraints.Min(5) @jakarta.validation.constraints.Max(100) int candidateResults) {}
  public enum RetrievalRecommendationDecision { APPLY, REJECT }
  public record RetrievalRecommendationDecisionRequest(
      @jakarta.validation.constraints.NotNull RetrievalRecommendationDecision decision) {}
  public record RetrievalRecommendationResponse(
      UUID id, RetrievalConfigResponse current, RetrievalConfigResponse proposed, String status,
      Instant createdAt, Instant decidedAt, String decidedBy) {}
  public record PromptVersionResponse(String version, String instruction, String status) {}
  public record PromptVersionRequest(
      @NotBlank @Size(max = 40) String version,
      @NotBlank @Size(max = 20_000) String instruction) {}
  public record ImprovementEventResponse(String eventType, String detail, Instant createdAt) {}
  public enum OpsReadinessState { HEALTHY, DEGRADED, UNAVAILABLE, UNKNOWN }
  public record OpsReadinessResponse(OpsReadinessState state, Instant checkedAt) {}

}
