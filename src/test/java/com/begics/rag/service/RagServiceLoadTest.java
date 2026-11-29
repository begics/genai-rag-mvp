package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.storage.S3DocumentReader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@Tag("load")
@EnabledIfSystemProperty(named = "rag.load-tests", matches = "true")
class RagServiceLoadTest {
  private static final int REQUEST_COUNT = 256;
  private static final int CONCURRENCY = 16;
  private static final UUID WORKSPACE_ID = UUID.fromString("2cc9c1ba-1a15-4f4a-9c2c-2aa7e52cc533");

  @Test
  void completesConcurrentQueryLoadThroughEmbeddingRetrievalRerankingAnswerAndGrounding() throws Exception {
    DocumentStore store = mock(DocumentStore.class);
    S3DocumentReader reader = mock(S3DocumentReader.class);
    AtomicInteger embeddingCalls = new AtomicInteger();
    AtomicInteger retrievalCalls = new AtomicInteger();
    AtomicInteger rerankingCalls = new AtomicInteger();
    AtomicInteger answerCalls = new AtomicInteger();
    AtomicInteger groundingCalls = new AtomicInteger();
    EmbeddingModel embeddings = new EmbeddingModel() {
      @Override
      public float[] embed(String text) {
        embeddingCalls.incrementAndGet();
        return new float[] {1, 0};
      }

      @Override
      public List<float[]> embedAll(List<String> texts) {
        return texts.stream().map(ignored -> new float[] {1, 0}).toList();
      }

      @Override
      public String modelId() {
        return "load-test-model";
      }
    };
    when(store.search(any(UUID.class), anyString(), any(), anyString(), anyInt()))
        .thenAnswer(invocation -> {
          retrievalCalls.incrementAndGet();
          String question = invocation.getArgument(1);
          return List.of(new RetrievedChunk(
              "doc-" + question, "synthetic.txt", 0, "evidence for " + question, 0.9));
        });
    Reranker reranker = (question, candidates, limit) -> {
      rerankingCalls.incrementAndGet();
      return candidates.stream().limit(limit).toList();
    };
    RagService service = new RagService(
        store, embeddings,
        (question, context) -> {
          answerCalls.incrementAndGet();
          return "answer for " + question;
        },
        reranker, reader, new TextChunker(), new RequestGuardrails(""),
        (question, answer, context) -> {
          groundingCalls.incrementAndGet();
          return context.contains("evidence for " + question);
        });

    ExecutorService executor = Executors.newFixedThreadPool(CONCURRENCY);
    CountDownLatch ready = new CountDownLatch(CONCURRENCY);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<ApiModels.QueryResponse>> responses = new ArrayList<>(REQUEST_COUNT);
    try {
      for (int request = 0; request < REQUEST_COUNT; request++) {
        int requestId = request;
        responses.add(executor.submit(() -> {
          ready.countDown();
          if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Concurrent load test did not start");
          }
          String question = "synthetic question " + requestId;
          return service.query(new ApiModels.QueryRequest(question), WORKSPACE_ID);
        }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
      start.countDown();

      for (int request = 0; request < responses.size(); request++) {
        long remaining = deadline - System.nanoTime();
        assertThat(remaining).as("load-test completion deadline").isPositive();
        ApiModels.QueryResponse response = responses.get(request).get(remaining, TimeUnit.NANOSECONDS);
        assertThat(response.answer()).isEqualTo("answer for synthetic question " + request);
        assertThat(response.sources()).hasSize(1);
        assertThat(response.sources().getFirst().documentId())
            .isEqualTo("doc-synthetic question " + request);
      }
    } finally {
      start.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }

    assertThat(embeddingCalls).hasValue(REQUEST_COUNT);
    assertThat(retrievalCalls).hasValue(REQUEST_COUNT);
    assertThat(rerankingCalls).hasValue(REQUEST_COUNT);
    assertThat(answerCalls).hasValue(REQUEST_COUNT);
    assertThat(groundingCalls).hasValue(REQUEST_COUNT);
  }
}
