package com.begics.rag.retrieval;

import com.begics.rag.model.QueryRewriter;
import com.begics.rag.model.RetrievalGrader;
import com.begics.rag.model.Reranker;
import com.begics.rag.store.ImprovementStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Wires corrective retrieval in front of the hybrid search. On by default ({@code rag.corrective.enabled}); with it
 * off, questions use the hybrid search alone. The grader and rewriter come from the model provider; the offline
 * provider has neither, so its evidence stays unchecked unless reranker scores decide.
 */
@Configuration(proxyBeanMethods = false)
class CorrectiveRetrievalConfiguration {
  @Bean
  RetrievalEvaluator retrievalEvaluator(
      ObjectProvider<RetrievalGrader> grader,
      @Value("${rag.corrective.grader-enabled:true}") boolean graderEnabled,
      @Value("${rag.corrective.score.upper:0.5}") double upper,
      @Value("${rag.corrective.score.lower:0.05}") double lower) {
    return new RetrievalEvaluator(graderEnabled ? grader.getIfAvailable() : null, upper, lower);
  }

  @Bean
  @Primary
  Retriever correctiveRetriever(
      HybridRetriever hybrid, RetrievalEvaluator evaluator, ObjectProvider<QueryRewriter> rewriter, Reranker reranker,
      ImprovementStore improvementStore, OpenTelemetry openTelemetry, MeterRegistry meters,
      @Value("${rag.corrective.enabled:true}") boolean enabled,
      @Value("${rag.corrective.max-rounds:1}") int maxRounds) {
    if (!enabled) {
      return hybrid::retrieve;
    }
    return new CorrectiveRetriever(hybrid, evaluator, rewriter.getIfAvailable(), reranker, improvementStore,
        maxRounds, openTelemetry, meters);
  }
}
