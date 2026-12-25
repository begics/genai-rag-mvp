package com.begics.rag.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SharedContractCoverageTest {
  @Test
  void exercisesApiConvenienceConstructors() {
    var job = new ApiModels.IndexingJobResponse(
        UUID.randomUUID(), "a.txt", "COMPLETED", "COMPLETED", 2, null, "INDEX");
    assertThat(job.attemptCount()).isZero();
    assertThat(job.reviewFindings()).isEqualTo("[]");
    assertThat(new ApiModels.QueryRequest("q").promptVersion()).isNull();
    assertThat(new ApiModels.QueryRequest("q", "a", "text").assistantMode()).isNull();
    assertThat(new ApiModels.SourceReference("d", "a.txt", 0).excerpt()).isEmpty();
    assertThat(new ApiModels.ExecutionMetadata("chat", "plan", "ground", true).traceId()).isNull();
    assertThat(new ApiModels.QueryResponse("answer", List.of()).executionMetadata()).isNull();
    assertThat(new ApiModels.AgentQueryResponse("answer", List.of(), List.of(), 3)
        .executionMetadata()).isNull();
  }

  @Test
  void indexingJobResponsesCarryProgressAndTheOlderFormsLeaveItOut() {
    var running = new ApiModels.IndexingJobResponse(
        UUID.randomUUID(), "a.pdf", "PROCESSING", "EMBEDDING", 0, null, "INDEX", "[]", null,
        null, null, null, null, null, null, null, 1, null, 120, 480, 12_500L);
    assertThat(running.progressDone()).isEqualTo(120);
    assertThat(running.progressTotal()).isEqualTo(480);
    assertThat(running.stageElapsedMillis()).isEqualTo(12_500L);

    var older = new ApiModels.IndexingJobResponse(
        UUID.randomUUID(), "a.pdf", "PROCESSING", "EMBEDDING", 0, null, "INDEX", "[]", null,
        null, null, null, null, null, null, null, 1, null);
    assertThat(older.progressDone()).isNull();
    assertThat(older.progressTotal()).isNull();
    assertThat(older.stageElapsedMillis()).isNull();
  }

  @Test
  void preservesIndexingChunkSearchContent() {
    var chunk = new IndexingTarget.IndexingChunk(0, "Original", 2, 10L, 20L)
        .withSearchContent("Q: Why?\nA: Because.");

    assertThat(chunk.searchableContent()).isEqualTo("Original\n\nQ: Why?\nA: Because.");
    assertThat(new IndexingTarget.IndexingChunk(0, "Plain").searchableContent()).isEqualTo("Plain");
  }

  @Test
  void retainsDocumentParserAndScreeningResults() {
    var parserResult = new com.begics.rag.domain.DocumentParser.Result("# Heading", null);
    var screening = new com.begics.rag.model.DocumentRiskScreening.ScreeningResult(List.of(
        new com.begics.rag.model.DocumentRiskScreening.Finding("TEST", "evidence", "line", "low")));
    var workflow = new FileWorkflowDocumentAccess.IndexedDocument("id", "a.txt", 1, 20);

    assertThat(parserResult.markdown()).isEqualTo("# Heading");
    assertThat(screening.findings()).hasSize(1);
    assertThat(workflow.chunks()).isOne();
    assertThat(new ApiModels.OpsReadinessResponse(
        ApiModels.OpsReadinessState.HEALTHY, Instant.EPOCH).state())
        .isEqualTo(ApiModels.OpsReadinessState.HEALTHY);
  }

  @Test
  void carriesReplacedVersionsAndTheFirstSearchScoreWithoutBreakingOlderCallers() {
    var older = new FileWorkflowDocumentAccess.IndexedDocument("old", "v3.txt", 1, 20, "new");
    assertThat(older.replacedBy()).isEqualTo("new");
    assertThat(new FileWorkflowDocumentAccess.IndexedDocument("id", "a.txt", 1, 20).replacedBy()).isNull();
    assertThat(new ApiModels.IndexedDocumentResponse("old", "v3.txt", 1, "new").replacedBy()).isEqualTo("new");
    assertThat(new ApiModels.IndexedDocumentResponse("id", "a.txt", 1).replacedBy()).isNull();
    UUID newer = UUID.randomUUID();
    assertThat(new ApiModels.ReplacedByRequest(newer).documentId()).isEqualTo(newer);

    FileWorkflowDocumentAccess access = new FileWorkflowDocumentAccess() {
      @Override
      public List<IndexedDocument> listDocuments(UUID workspaceId) {
        return List.of();
      }

      @Override
      public java.util.Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber) {
        return java.util.Optional.empty();
      }

      @Override
      public void deleteBySource(UUID workspaceId, String source) {}

      @Override
      public long indexedUsage(String ownerSubject) {
        return 0;
      }
    };
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> access.markReplaced(newer, newer, null))
        .isInstanceOf(UnsupportedOperationException.class);

    var check = new ApiModels.RetrievalCheck("CORRECT", "INCORRECT", true, List.of("q"), null, 0.8, List.of(), 0.04);
    assertThat(check.firstTopScore()).isEqualTo(0.04);
    assertThat(check.withSuggestions(List.of()).firstTopScore()).isEqualTo(0.04);
    // Older callers without a first score: without a second search the two are the same.
    assertThat(new ApiModels.RetrievalCheck("CORRECT", "CORRECT", false, List.of(), null, 0.7, List.of())
        .firstTopScore()).isEqualTo(0.7);
  }

  @Test
  void constructsAllTransportRecordsUsedAcrossServiceBoundaries() {
    UUID id = UUID.randomUUID();
    Instant now = Instant.EPOCH;
    List.of(
        new ApiModels.IngestRequest("text", "source"),
        new ApiModels.S3IngestRequest("key"),
        new ApiModels.IngestResponse("id", 1),
        new ApiModels.ReindexResponse(1),
        new ApiModels.UploadResponse("key", "file", "text/plain", 1, true),
        new ApiModels.QueryRequest("question"),
        new ApiModels.DocumentStatisticsEvidence(1L, 1L, 1L, 1, 0, 0, null),
        new ApiModels.SourceReference("d", "source", 0, "excerpt"),
        new ApiModels.AgentQueryRequest("q", null, null, "general"),
        new ApiModels.AgentStepResponse("tool", "done", "title", "detail", 1),
        new ApiModels.DocumentContentResponse("d", "file", "text", 0),
        new ApiModels.AnswerFeedbackRequest("q", "a", true, "comment", List.of("s")),
        new ApiModels.AnswerFeedbackSummaryResponse(1, 1, 0, 100),
        new ApiModels.WorkspaceRequest("workspace"),
        new ApiModels.IndexedDocumentResponse("id", "source", 1),
        new ApiModels.PipelineInfoResponse("p", "e", "model", 1, "r", "model",
            "c", "model", "planner", "tools", 3, 1, 1, "transcription",
            List.of(new ApiModels.PipelineStage("stage", "pkg", List.of("component")))),
        new ApiModels.StorageFileResponse(
            "key", "file", 1, true, true, 1, 1, "INDEXED", "COMPLETED", null),
        new ApiModels.StorageUsageResponse(1, 2, 1, 2, List.of()),
        new ApiModels.SelfImprovementCycleResponse(1, java.util.Map.of("NONE", 1), 1, null),
        new ApiModels.KnowledgeGapResponse("topic", "question", 1),
        new ApiModels.RetrievalConfigResponse(5, 20),
        new ApiModels.RetrievalConfigRequest(5, 20),
        new ApiModels.RetrievalRecommendationDecisionRequest(ApiModels.RetrievalRecommendationDecision.APPLY),
        new ApiModels.RetrievalRecommendationResponse(
            id, new ApiModels.RetrievalConfigResponse(5, 20), new ApiModels.RetrievalConfigResponse(6, 30),
            "PENDING", java.time.Instant.EPOCH, null, null),
        new ApiModels.PromptVersionResponse("v1", "instruction", "ACTIVE"),
        new ApiModels.PromptVersionRequest("v1", "instruction"),
        new ApiModels.ImprovementEventResponse("event", "detail", now));
    new IndexingTarget.IndexDocumentRequest("source", id, id);
    new IndexingTarget.IndexingResult("document", 1);
    new IndexingTarget.IndexingChunkArtifact(id, id,
        List.of(new IndexingTarget.IndexingChunk(0, "text")));
    new IndexingTarget.IndexingChunkArtifact(id, id,
        List.of(new IndexingTarget.IndexingChunk(0, "text")),
        new com.begics.rag.domain.TextStatistics(4, 4, 1));
    new IndexingTarget.IndexingChunkArtifact(id, id,
        List.of(new IndexingTarget.IndexingChunk(0, "text")),
        new com.begics.rag.domain.TextStatistics(4, 4, 1),
        new com.begics.rag.domain.DocumentLayout(1, 0, 0));
    new IndexingTarget.ReindexRequest(id);
    new IndexingTarget.ReindexResult(1);
    new FileWorkflowDocumentAccess.SourceChunk("source", "content");
    new com.begics.rag.domain.IdempotencyConflictException();
    new com.begics.rag.model.ScreeningResponseException("invalid");
  }
}
