package com.begics.rag.retrieval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The passage selection settings for the running application (tests construct retrievers without them). */
@Configuration(proxyBeanMethods = false)
class RetrievalOptionsConfiguration {
  @Bean
  RetrievalOptions retrievalOptions(
      @Value("${rag.retrieval.neighbours:1}") int neighbours,
      @Value("${rag.retrieval.max-per-document:3}") int maxPerDocument,
      @Value("${rag.retrieval.broad-questions:true}") boolean broadQuestions,
      com.begics.rag.ablation.AblationSettings ablation) {
    return new RetrievalOptions(ablation.neighbours(neighbours), ablation.maxPerDocument(maxPerDocument),
        ablation.broadQuestions(broadQuestions));
  }
}
