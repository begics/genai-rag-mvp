package com.begics.rag.contract;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class ApiModels {
  private ApiModels() {}
  public record IngestRequest(@NotBlank @Size(max = 5_000_000) String text,
                              @NotBlank @Size(max = 500) String source) {}
  public record S3IngestRequest(@NotBlank @Size(max = 500) String key) {}
  public record IngestResponse(String documentId, int chunks) {}
  public record ReindexResponse(int chunksEmbedded) {}
  public record IndexingJobResponse(
      UUID id, String source, String status, String stage, int chunks, String errorMessage, String jobType,
      String reviewFindings, Instant screenedAt,
      String submittedBy, String uploadedBy, Instant uploadedAt, String reviewedBy, Instant reviewedAt,
      String indexedDocumentId, Instant indexedAt, int attemptCount, Instant nextAttemptAt) {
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
  public record UploadResponse(String key, String filename, String contentType, long sizeBytes,
                               boolean indexable) {}
  public record QueryRequest(@NotBlank @Size(max = 10_000) String question,
                             @Size(max = 500) String source,
                             @Size(max = 20) String documentType,
                             @Size(max = 20) String assistantMode,
                             @Size(max = 200) String chatModel,
                             @Size(max = 200) String promptVersion) {
    public QueryRequest(String question, String source, String documentType, String assistantMode,
        String chatModel) {
      this(question, source, documentType, assistantMode, chatModel, null);
    }
    public QueryRequest(String question, String source, String documentType, String assistantMode) {
      this(question, source, documentType, assistantMode, null, null);
    }
    public QueryRequest(String question) {
      this(question, null, null, null, null, null);
    }
    public QueryRequest(String question, String source, String documentType) {
      this(question, source, documentType, null, null, null);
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
  public record ExecutionMetadata(
      String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit,
      UUID diagnosticId, String traceId) {
    public ExecutionMetadata(
        String answerModelId, String plannerModelId, String groundingModelId, Boolean answerCacheHit) {
      this(answerModelId, plannerModelId, groundingModelId, answerCacheHit, null, null);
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
      @Size(max = 200) String chatModel,
      @Size(max = 200) String plannerModel) {
    public AgentQueryRequest(String question, String source, String documentType, String assistantMode) {
      this(question, source, documentType, assistantMode, null, null);
    }
  }
  public record ModelCatalogResponse(
      List<String> chatModels, String defaultChatModel, List<String> plannerModels, String defaultPlannerModel) {}
  public record AgentStepResponse(
      String tool, String status, String title, String detail, long durationMillis) {}
  public record AgentQueryResponse(
      String answer, List<SourceReference> sources, List<AgentStepResponse> steps,
      DocumentCompareResponse comparison, int maxSteps, ExecutionMetadata executionMetadata) {
    public AgentQueryResponse(
        String answer, List<SourceReference> sources, List<AgentStepResponse> steps,
        DocumentCompareResponse comparison, int maxSteps) {
      this(answer, sources, steps, comparison, maxSteps, null);
    }
  }
  public record DocumentContentResponse(String documentId, String filename, String text, int matchOffset) {}
  public record DocumentCompareRequest(
      @NotBlank @Size(max = 500) String firstKey,
      @NotBlank @Size(max = 500) String secondKey) {}
  public record DocumentCompareResponse(
      String firstFilename, String secondFilename, List<String> removedParagraphs,
      List<String> addedParagraphs) {}
  public record InvoiceValidationIssue(String field, String message) {}
  public record InvoiceValidationResponse(List<InvoiceValidationIssue> issues) {}
  public record InvoiceCheckRequest(
      @NotBlank @Size(max = 500) String key,
      @Size(max = 500) String supplier,
      @Size(max = 200) String invoiceNumber,
      LocalDate invoiceDate,
      LocalDate dueDate,
      String currency,
      @jakarta.validation.constraints.DecimalMin("0.0") BigDecimal total) {}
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
  public record InvoiceExtractionRequest(@NotBlank @Size(max = 500) String key) {}
  public record InvoiceField<T>(T value, String evidence) {}
  public record InvoiceExtractionResponse(
      InvoiceField<String> supplier,
      InvoiceField<String> invoiceNumber,
      InvoiceField<LocalDate> invoiceDate,
      InvoiceField<LocalDate> dueDate,
      InvoiceField<String> currency,
      InvoiceField<BigDecimal> total,
      List<InvoiceValidationIssue> validationIssues) {
    public InvoiceExtractionResponse(
        InvoiceField<String> supplier,
        InvoiceField<String> invoiceNumber,
        InvoiceField<LocalDate> invoiceDate,
        InvoiceField<LocalDate> dueDate,
        InvoiceField<String> currency,
        InvoiceField<BigDecimal> total) {
      this(supplier, invoiceNumber, invoiceDate, dueDate, currency, total, List.of());
    }
  }
  public record WorkspaceRequest(@NotBlank @Size(max = 120) String name) {}
  public record IndexedDocumentResponse(String id, String source, int chunks) {}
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
  public record StorageUsageResponse(
      long s3UsedBytes, long s3LimitBytes, long indexUsedBytes, long indexLimitBytes,
      List<StorageFileResponse> files) {}

  public record SelfImprovementCycleResponse(
      int classified, java.util.Map<String, Integer> failureModes, int gapsRecorded, boolean retrievalTuned) {}
  public record KnowledgeGapResponse(String topic, String representativeQuestion, int unhelpfulCount) {}
  public record RetrievalConfigResponse(int maxResults, int candidateResults) {}
  public record RetrievalConfigRequest(
      @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(20) int maxResults,
      @jakarta.validation.constraints.Min(5) @jakarta.validation.constraints.Max(100) int candidateResults) {}
  public record PromptVersionResponse(String version, String instruction, String status) {}
  public record PromptVersionRequest(
      @NotBlank @Size(max = 40) String version,
      @NotBlank @Size(max = 20_000) String instruction) {}
  public record ImprovementEventResponse(String eventType, String detail, Instant createdAt) {}

  // Document-Store Service DTOs
  public record DocumentDto(
      String id,
      String workspaceId,
      @NotBlank @Size(max = 500) String title,
      String source,
      String status,
      Instant createdAt,
      Instant updatedAt,
      String createdBy) {}

  public record CreateDocumentRequest(
      @NotBlank @Size(max = 500) String title,
      @Size(max = 200) String source) {}

  public record UpdateDocumentRequest(
      @Size(max = 500) String title,
      @Size(max = 20) String status) {}

  public record WorkspaceDto(
      String id,
      @NotBlank @Size(max = 120) String name,
      Instant createdAt) {}

  public record WorkspaceMemberDto(
      String workspaceId,
      String subject,
      String role,
      Instant createdAt) {}

  public record AddWorkspaceMemberRequest(
      @NotBlank String subject,
      @NotBlank String role) {}

  public record UpdateWorkspaceMemberRequest(
      @NotBlank String role) {}
}
