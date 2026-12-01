package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.ChatModel;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.store.DocumentStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagServiceTest {
  private final DocumentStore store = Mockito.mock(DocumentStore.class);
  private final EmbeddingModel embeddings = new EmbeddingModel() {
    @Override
    public float[] embed(String text) {
      return new float[] {1, 0};
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
      return texts.stream().map(text -> new float[] {1, 0}).toList();
    }

    @Override
    public String modelId() {
      return "test-model-v1";
    }
  };
  private final ChatModel chat = (question, context) -> "answer";
  private final Reranker reranker = (query, candidates, limit) -> candidates.stream().limit(limit).toList();
  private final ApprovedDocumentChunkReader approvedChunks = Mockito.mock(ApprovedDocumentChunkReader.class);
  private final RagService service = new RagService(store, embeddings, chat, reranker, approvedChunks);

  @Test
  void embedsAndPersistsChunksForTheRequestedDocument() {
    when(store.save(any(UUID.class), anyString(), anyList(), anyList(), anyString(), any())).thenReturn("doc-1");
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    when(approvedChunks.readApprovedChunks(workspaceId, jobId))
        .thenReturn(artifact(workspaceId, jobId, "hello"));
    IndexingTarget.IndexingResult response = service.indexDocument(new IndexingTarget.IndexDocumentRequest(
        "uploads/source.txt", workspaceId, jobId));
    assertThat(response).isEqualTo(new IndexingTarget.IndexingResult("doc-1", 1));
    verify(store).save(eq(workspaceId), eq("uploads/source.txt"), eq(List.of("hello")), anyList(),
        eq("test-model-v1"), eq(jobId));
  }

  @Test
  void rejectsEmptyChunkArtifactsBeforeEmbeddingOrPersistence() {
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    when(approvedChunks.readApprovedChunks(workspaceId, jobId))
        .thenReturn(new IndexingChunkArtifact(workspaceId, jobId, List.of()));
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> service.indexDocument(new IndexingTarget.IndexDocumentRequest(
            "uploads/empty.txt", workspaceId, jobId)))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(org.springframework.http.HttpStatus.BAD_GATEWAY);

    Mockito.verifyNoInteractions(store);
  }

  @Test
  void rejectsIncompleteEmbeddingBatchesWithoutPersistingPartialVectors() {
    EmbeddingModel incompleteEmbeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        return new float[] {1, 0};
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        return List.of();
      }

      @Override
      public String modelId() {
        return "test-model-v1";
      }
    };
    RagService incompleteService =
        new RagService(store, incompleteEmbeddings, chat, reranker, approvedChunks);
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    when(approvedChunks.readApprovedChunks(workspaceId, jobId))
        .thenReturn(artifact(workspaceId, jobId, "valid source text"));

    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> incompleteService.indexDocument(new IndexingTarget.IndexDocumentRequest(
            "uploads/source.txt", workspaceId, jobId)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Embedding provider returned a different number of vectors than inputs");

    Mockito.verifyNoInteractions(store);
  }

  @Test
  void chunksApprovedDocumentTextBeforeEmbeddingAndPersistence() {
    UUID workspaceId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    List<String> chunks = List.of("approved passage one", "approved passage two");
    when(approvedChunks.readApprovedChunks(workspaceId, documentId))
        .thenReturn(artifact(workspaceId, documentId, chunks.toArray(String[]::new)));
    when(store.save(any(UUID.class), anyString(), anyList(), anyList(), anyString(), any()))
        .thenReturn(documentId.toString());

    IndexingTarget.IndexingResult result = service.indexDocument(
        new IndexingTarget.IndexDocumentRequest("uploads/source.txt", workspaceId, documentId));

    assertThat(result).isEqualTo(new IndexingTarget.IndexingResult(documentId.toString(), chunks.size()));
    verify(store).save(eq(workspaceId), eq("uploads/source.txt"), eq(chunks),
        anyList(), eq("test-model-v1"), eq(documentId));
  }

  @Test
  void batchesEmbeddingRequestsDuringIndexing() {
    AtomicInteger batchCalls = new AtomicInteger();
    EmbeddingModel batchModel = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        throw new AssertionError("Ingestion should use batch embedding");
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        batchCalls.incrementAndGet();
        return texts.stream().map(text -> new float[] {1, 0}).toList();
      }
    };
    when(store.save(any(UUID.class), anyString(), anyList(), anyList(), anyString(), any())).thenReturn("doc-batch");
    RagService batchService =
        new RagService(store, batchModel, chat, reranker, approvedChunks);

    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    List<String> content = java.util.stream.IntStream.range(0, 205)
        .mapToObj(index -> "chunk " + index)
        .toList();
    when(approvedChunks.readApprovedChunks(workspaceId, jobId))
        .thenReturn(artifact(workspaceId, jobId, content.toArray(String[]::new)));
    IndexingTarget.IndexingResult response = batchService.indexDocument(
        new IndexingTarget.IndexDocumentRequest("uploads/batch.txt", workspaceId, jobId));

    assertThat(response.chunks()).isEqualTo(205);
    assertThat(batchCalls.get()).isEqualTo((response.chunks() + 99) / 100);
  }

  @Test
  void rejectsChunksWithInvalidSequenceBeforeEmbeddingOrPersistence() {
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    when(approvedChunks.readApprovedChunks(workspaceId, jobId)).thenReturn(
        new IndexingChunkArtifact(workspaceId, jobId, List.of(new IndexingChunk(1, "chunk"))));

    org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.indexDocument(
        new IndexingTarget.IndexDocumentRequest("uploads/large.txt", workspaceId, jobId)))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(org.springframework.http.HttpStatus.BAD_GATEWAY);

    Mockito.verifyNoInteractions(store);
  }

  private static IndexingChunkArtifact artifact(UUID workspaceId, UUID jobId, String... contents) {
    List<IndexingChunk> chunks = java.util.stream.IntStream.range(0, contents.length)
        .mapToObj(index -> new IndexingChunk(index, contents[index]))
        .toList();
    return new IndexingChunkArtifact(workspaceId, jobId, chunks);
  }

  @Test
  void queriesRetrievedContentAndReferences() {
    String objectKey = "uploads/workspace-id/private-id/source.txt";
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", objectKey, 3, "retrieved text", 0.9)));
    ApiModels.QueryResponse response = service.query(new ApiModels.QueryRequest("question"));
    assertThat(response.answer()).isEqualTo("answer");
    assertThat(response.sources()).containsExactly(
        new ApiModels.SourceReference("doc-1", "source.txt", 3, "retrieved text"));
    verify(store).search(eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID),
        eq("question"), any(), eq("test-model-v1"), eq(20));
  }

  @Test
  void rejectsAConfiguredTopicBeforeEmbeddingOrSearching() {
    RequestGuardrails guardrails = new RequestGuardrails("synthetic blocked marker");
    RagService guarded = new RagService(store, embeddings, chat, reranker,
        guardrails, (question, answer, context) -> true);

    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> guarded.query(new ApiModels.QueryRequest("Synthetic blocked marker")))
        .isInstanceOf(ResponseStatusException.class);

    Mockito.verifyNoInteractions(store);
  }

  @Test
  void abstainsWhenGroundingVerificationDoesNotConfirmSupport() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "source passage", 0.9)));
    AtomicInteger chatCalls = new AtomicInteger();
    AtomicInteger groundingCalls = new AtomicInteger();
    RagService guarded = new RagService(store, embeddings,
        (question, context) -> {
          chatCalls.incrementAndGet();
          return "unverified answer";
        }, reranker,
        new RequestGuardrails(""),
        (question, answer, context) -> {
          groundingCalls.incrementAndGet();
          return false;
        });

    ApiModels.QueryResponse response = guarded.query(new ApiModels.QueryRequest("question"));
    guarded.query(new ApiModels.QueryRequest("question"));

    assertThat(response.answer()).contains("could not verify");
    assertThat(response.sources()).hasSize(1);
    assertThat(chatCalls).hasValue(2);
    assertThat(groundingCalls).hasValue(2);
  }

  @Test
  void cachesOnlyGroundedAnswersAndScopesThemToWorkspaceAndRetrievedEvidence() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    RetrievedChunk firstEvidence = new RetrievedChunk("doc-1", "source.txt", 0, "same evidence", 0.9);
    RetrievedChunk otherWorkspaceEvidence =
        new RetrievedChunk("doc-2", "source.txt", 0, "same evidence", 0.9);
    RetrievedChunk changedEvidence = new RetrievedChunk("doc-1", "source.txt", 0, "changed evidence", 0.9);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of(firstEvidence), List.of(firstEvidence), List.of(otherWorkspaceEvidence),
            List.of(changedEvidence), List.of(firstEvidence));
    AtomicInteger embeddingCalls = new AtomicInteger();
    EmbeddingModel countingEmbeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        embeddingCalls.incrementAndGet();
        return new float[] {1, 0};
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        return texts.stream().map(text -> new float[] {1, 0}).toList();
      }

      @Override
      public String modelId() {
        return "test-model-v1";
      }
    };
    AtomicInteger chatCalls = new AtomicInteger();
    AtomicInteger groundingCalls = new AtomicInteger();
    RagService cachingService = new RagService(store, countingEmbeddings,
        (question, context) -> "answer-" + chatCalls.incrementAndGet(), reranker,
        new RequestGuardrails(""),
        (question, answer, context) -> {
          groundingCalls.incrementAndGet();
          return true;
        }, new RagQueryCache(10, Duration.ofMinutes(5), new SimpleMeterRegistry()));

    ApiModels.QueryResponse first = cachingService.query(
        new ApiModels.QueryRequest("question"), firstWorkspace);
    ApiModels.QueryResponse repeated = cachingService.query(
        new ApiModels.QueryRequest("question"), firstWorkspace);
    ApiModels.QueryResponse otherWorkspace = cachingService.query(
        new ApiModels.QueryRequest("question"), secondWorkspace);
    ApiModels.QueryResponse updatedEvidence = cachingService.query(
        new ApiModels.QueryRequest("question"), firstWorkspace);
    ApiModels.QueryResponse differentProfile = cachingService.query(
        new ApiModels.QueryRequest("question", null, null, "summary"), firstWorkspace);

    assertThat(first.answer()).isEqualTo("answer-1");
    assertThat(repeated.answer()).isEqualTo("answer-1");
    assertThat(otherWorkspace.answer()).isEqualTo("answer-2");
    assertThat(updatedEvidence.answer()).isEqualTo("answer-3");
    assertThat(differentProfile.answer()).isEqualTo("answer-4");
    assertThat(embeddingCalls).hasValue(1);
    assertThat(chatCalls).hasValue(4);
    assertThat(groundingCalls).hasValue(4);
    assertThat(updatedEvidence.sources().getFirst().excerpt()).isEqualTo("changed evidence");
  }

  @Test
  void runsPlannedSearchQueriesThenDeduplicatesCandidatesBeforeReranking() {
    RetrievedChunk shared = new RetrievedChunk("doc-1", "source.txt", 0, "shared passage", 0.9);
    RetrievedChunk focused = new RetrievedChunk("doc-2", "manual.txt", 1, "focused passage", 0.8);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenAnswer(invocation -> invocation.getArgument(1).equals("setup overview")
            ? List.of(shared) : List.of(shared, focused));
    List<RetrievedChunk> rerankedCandidates = new java.util.ArrayList<>();
    RagService multiQueryService = new RagService(store, embeddings,
        (question, context) -> context, (query, candidates, limit) -> {
          rerankedCandidates.addAll(candidates);
          return candidates;
        });

    ApiModels.QueryResponse result = multiQueryService.queryWithSearchQueries(
        "How do I set it up?", List.of("setup overview", "setup prerequisites"),
        WorkspaceAccessService.LEGACY_WORKSPACE_ID, null, null);

    assertThat(result.answer()).contains("shared passage", "focused passage");
    assertThat(rerankedCandidates).containsExactly(shared, focused);
    verify(store).search(eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), eq("setup overview"),
        any(), eq("test-model-v1"), eq(20));
    verify(store).search(eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), eq("setup prerequisites"),
        any(), eq("test-model-v1"), eq(20));
  }

  @Test
  void batchesUncachedMultiQueryEmbeddingsIntoASingleEmbedAllCall() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of());
    AtomicInteger embedAllCalls = new AtomicInteger();
    List<List<String>> batchedInputs = new java.util.ArrayList<>();
    EmbeddingModel batchingEmbeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        throw new AssertionError("Expected batched embedAll for multiple uncached queries");
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        embedAllCalls.incrementAndGet();
        batchedInputs.add(List.copyOf(texts));
        return texts.stream().map(text -> new float[] {1, 0}).toList();
      }

      @Override
      public String modelId() {
        return "test-model-v1";
      }
    };
    RagService batchingService = new RagService(store, batchingEmbeddings,
        (question, context) -> "answer", reranker);

    batchingService.queryWithSearchQueries(
        "How do I configure it?", List.of("q1", "q2", "q3"),
        WorkspaceAccessService.LEGACY_WORKSPACE_ID, null, null);

    assertThat(embedAllCalls).hasValue(1);
    assertThat(batchedInputs).containsExactly(List.of("q1", "q2", "q3"));
  }

  @Test
  void forwardsSourceAndDocumentTypeFiltersToRetrieval() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class),
        org.mockito.ArgumentMatchers.any(DocumentStore.DocumentFilter.class))).thenReturn(List.of());
    DocumentStore.DocumentFilter filter = new DocumentStore.DocumentFilter("manual.pdf", "pdf");

    service.query(new ApiModels.QueryRequest("question", "manual.pdf", "pdf"),
        WorkspaceAccessService.LEGACY_WORKSPACE_ID, filter);

    verify(store).search(eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), eq("question"), any(),
        eq("test-model-v1"), eq(20), eq(filter));
  }

  @Test
  void appliesASelectedAssistantProfileOnlyToTheAnswerPrompt() {
    RetrievedChunk chunk = new RetrievedChunk("doc-1", "source.txt", 0, "source evidence", 0.9);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of(chunk));
    List<String> suppliedQuestions = new java.util.ArrayList<>();
    RagService profiledService = new RagService(store, embeddings,
        (question, context) -> {
          suppliedQuestions.add(question);
          return "answer";
        }, reranker);

    profiledService.query(new ApiModels.QueryRequest("How do I fix it?", null, null, "support"),
        WorkspaceAccessService.LEGACY_WORKSPACE_ID);

    assertThat(suppliedQuestions).containsExactly(
        "Answer as a product support assistant. Give concise troubleshooting steps and state "
            + "when the indexed sources do not establish a solution. Question: How do I fix it?");
    verify(store).search(eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), eq("How do I fix it?"),
        any(), eq("test-model-v1"), eq(20));
  }

  @Test
  void rejectsUnknownAssistantProfiles() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
        service.query(new ApiModels.QueryRequest("question", null, null, "unrestricted"),
            WorkspaceAccessService.LEGACY_WORKSPACE_ID))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
        .hasMessageContaining("Unsupported assistant mode");
  }

  @Test
  void sendsRetrievedCandidatesToTheRerankerBeforeBuildingAnswerContext() {
    RetrievedChunk lessRelevant = new RetrievedChunk("doc-1", "source.txt", 0, "less relevant", 0.9);
    RetrievedChunk moreRelevant = new RetrievedChunk("doc-2", "other.txt", 1, "more relevant", 0.7);
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenReturn(List.of(lessRelevant, moreRelevant));
    List<RetrievedChunk> reranked = new java.util.ArrayList<>();
    Reranker orderingReranker = (query, candidates, limit) -> {
      reranked.addAll(candidates);
      return List.of(moreRelevant);
    };
    List<String> suppliedContext = new java.util.ArrayList<>();
    RagService rerankedService = new RagService(store, embeddings,
        (question, context) -> {
          suppliedContext.add(context);
          return "answer";
        }, orderingReranker);

    ApiModels.QueryResponse response = rerankedService.query(new ApiModels.QueryRequest("question"));

    assertThat(reranked).containsExactly(lessRelevant, moreRelevant);
    assertThat(suppliedContext).containsExactly("more relevant\n");
    assertThat(response.sources())
        .containsExactly(new ApiModels.SourceReference("doc-2", "other.txt", 1, "more relevant"));
  }

  @Test
  void abstainsWithoutCallingTheChatModelWhenRetrievalIsEmpty() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of());
    RagService noMatchService = new RagService(store, embeddings,
        (question, context) -> { throw new AssertionError("chat model must not be called"); },
        reranker);
    ApiModels.QueryResponse response = noMatchService.query(new ApiModels.QueryRequest("question"));
    assertThat(response.answer()).contains("could not find an answer");
    assertThat(response.sources()).isEmpty();
  }

  @Test
  void reportsStoreFailureRatherThanFabricatingSuccess() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class)))
        .thenThrow(new IllegalStateException("database unavailable"));
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.query(new ApiModels.QueryRequest("question")))
        .isInstanceOf(IllegalStateException.class).hasMessage("database unavailable");
  }

  @Test
  void reportsProviderFailureRatherThanFabricatingSuccess() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "retrieved text", 0.9)));
    AtomicInteger chatCalls = new AtomicInteger();
    RagService failingProviderService = new RagService(store, embeddings,
        (question, context) -> {
          chatCalls.incrementAndGet();
          throw new IllegalStateException("provider unavailable");
        },
        reranker);
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> failingProviderService.query(new ApiModels.QueryRequest("question")))
        .isInstanceOf(IllegalStateException.class).hasMessage("provider unavailable");
    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> failingProviderService.query(new ApiModels.QueryRequest("question")))
        .isInstanceOf(IllegalStateException.class).hasMessage("provider unavailable");
    assertThat(chatCalls).hasValue(2);
  }

  @Test
  void reportsRerankerFailureWithoutCallingTheAnswerModel() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "retrieved text", 0.9)));
    Reranker failingReranker = (question, candidates, limit) -> {
      throw new IllegalStateException("reranker unavailable");
    };
    RagService failingService =
        new RagService(store, embeddings, chat, failingReranker);

    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> failingService.query(new ApiModels.QueryRequest("question")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("reranker unavailable");
  }

  @Test
  void reportsGroundingVerifierFailureAndDoesNotCacheTheUnverifiedAnswer() {
    when(store.search(any(UUID.class), anyString(), any(), anyString(), any(Integer.class))).thenReturn(List.of(
        new RetrievedChunk("doc-1", "source.txt", 0, "retrieved text", 0.9)));
    AtomicInteger answerCalls = new AtomicInteger();
    AtomicInteger verificationCalls = new AtomicInteger();
    RagService failingService = new RagService(store, embeddings,
        (question, context) -> "answer-" + answerCalls.incrementAndGet(), reranker,
        new RequestGuardrails(""),
        (question, answer, context) -> {
          verificationCalls.incrementAndGet();
          throw new IllegalStateException("grounding verifier unavailable");
        });

    for (int attempt = 0; attempt < 2; attempt++) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
          () -> failingService.query(new ApiModels.QueryRequest("question")))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("grounding verifier unavailable");
    }

    assertThat(answerCalls).hasValue(2);
    assertThat(verificationCalls).hasValue(2);
  }

  @Test
  void reembedsMissingChunksInBatchesUntilTheStoreIsUpToDate() {
    when(store.findChunksWithStaleEmbeddings(WorkspaceAccessService.LEGACY_WORKSPACE_ID, "test-model-v1", 100))
        .thenReturn(List.of(new DocumentStore.ChunkToEmbed(7, "first"), new DocumentStore.ChunkToEmbed(8, "second")))
        .thenReturn(List.of());

    ApiModels.ReindexResponse response = new ApiModels.ReindexResponse(service.reindexMissingEmbeddings(
        new IndexingTarget.ReindexRequest(WorkspaceAccessService.LEGACY_WORKSPACE_ID)).chunksEmbedded());

    assertThat(response.chunksEmbedded()).isEqualTo(2);
    org.mockito.ArgumentCaptor<List<DocumentStore.EmbeddingUpdate>> updates =
        org.mockito.ArgumentCaptor.forClass(List.class);
    verify(store).updateEmbeddings(
        eq(WorkspaceAccessService.LEGACY_WORKSPACE_ID), updates.capture(), eq("test-model-v1"));
    assertThat(updates.getValue()).extracting(DocumentStore.EmbeddingUpdate::chunkId)
        .containsExactly(7L, 8L);
    assertThat(updates.getValue()).extracting(DocumentStore.EmbeddingUpdate::embedding)
        .containsExactly(new float[] {1, 0}, new float[] {1, 0});
  }

  @Test
  void reportsEmbeddingProviderFailureDuringReindex() {
    when(store.findChunksWithStaleEmbeddings(WorkspaceAccessService.LEGACY_WORKSPACE_ID, "test-model-v1", 100))
        .thenReturn(List.of(new DocumentStore.ChunkToEmbed(7, "first")));
    EmbeddingModel failingEmbeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        throw new IllegalStateException("embedding provider unavailable");
      }

      @Override
      public String modelId() {
        return "test-model-v1";
      }
    };
    RagService failingService = new RagService(
        store, failingEmbeddings, chat, reranker);

    org.assertj.core.api.Assertions.assertThatThrownBy(() -> failingService.reindexMissingEmbeddings(
        new IndexingTarget.ReindexRequest(WorkspaceAccessService.LEGACY_WORKSPACE_ID)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("embedding provider unavailable");
  }
}
