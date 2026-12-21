package com.begics.rag.testsupport;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.generation.AssistantPrompt;
import com.begics.rag.generation.ChatModel;
import com.begics.rag.generation.Generator;
import com.begics.rag.generation.GroundedGenerator;
import com.begics.rag.generation.GroundingVerifier;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.model.Reranker;
import com.begics.rag.retrieval.HybridRetriever;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.service.PaperSuggester;
import com.begics.rag.service.RagService;
import com.begics.rag.service.RequestGuardrails;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.ImprovementStore;
import com.begics.rag.store.NoopImprovementStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;

import java.time.Duration;

/**
 * Builds {@link RagService} for tests with the defaults tests rely on (no-op telemetry, a small cache, no improvement
 * store, no paper suggestions). Production code has one constructor for Spring and one with every collaborator.
 */
public final class RagServices {
  private RagServices() {}

  public static RagService of(
      Retriever retriever, Generator generator, RequestGuardrails guardrails, OpenTelemetry telemetry,
      MeterRegistry meters) {
    return new RagService(retriever, generator, guardrails, telemetry, meters, (PaperSuggester) null);
  }

  public static RagService of(
      Retriever retriever, Generator generator, RequestGuardrails guardrails, OpenTelemetry telemetry) {
    return of(retriever, generator, guardrails, telemetry, new SimpleMeterRegistry());
  }

  public static RagService of(
      Retriever retriever, ChatModel chat, RequestGuardrails guardrails, GroundingVerifier verifier,
      RagQueryCache cache, OpenTelemetry telemetry, ImprovementStore improvements) {
    return of(retriever,
        new GroundedGenerator(chat, verifier, cache, new AssistantPrompt(improvements), telemetry),
        guardrails, telemetry);
  }

  public static RagService of(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat, Reranker reranker,
      RequestGuardrails guardrails, GroundingVerifier verifier, RagQueryCache cache, OpenTelemetry telemetry,
      ImprovementStore improvements) {
    return of(new HybridRetriever(store, embeddings, reranker, cache, improvements, telemetry),
        chat, guardrails, verifier, cache, telemetry, improvements);
  }

  public static RagService of(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat, Reranker reranker,
      RequestGuardrails guardrails, GroundingVerifier verifier, RagQueryCache cache) {
    return of(store, embeddings, chat, reranker, guardrails, verifier, cache, OpenTelemetry.noop(),
        new NoopImprovementStore());
  }

  public static RagService of(
      DocumentStore store, EmbeddingModel embeddings, ChatModel chat, Reranker reranker,
      RequestGuardrails guardrails, GroundingVerifier verifier) {
    return of(store, embeddings, chat, reranker, guardrails, verifier, smallCache());
  }

  public static RagService of(DocumentStore store, EmbeddingModel embeddings, ChatModel chat, Reranker reranker) {
    return of(store, embeddings, chat, reranker, new RequestGuardrails(""), (question, answer, context) -> true);
  }

  private static RagQueryCache smallCache() {
    return new RagQueryCache(1_000, Duration.ofMinutes(5), new SimpleMeterRegistry());
  }
}
