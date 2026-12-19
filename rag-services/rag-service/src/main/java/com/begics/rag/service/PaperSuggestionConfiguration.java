package com.begics.rag.service;

import com.begics.rag.preparation.scholarly.ArxivSearchClient;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Offers arXiv suggestions to the answer pipeline. The client exists only when the paper import and suggestions are
 * enabled; it is looked up when needed, so without it no suggestions are made.
 */
@Configuration(proxyBeanMethods = false)
class PaperSuggestionConfiguration {
  @Bean
  PaperSuggester arxivPaperSuggester(ObjectProvider<ArxivSearchClient> arxiv) {
    return searchQuery -> {
      ArxivSearchClient client = arxiv.getIfAvailable();
      return client == null ? List.of() : client.suggest(searchQuery);
    };
  }
}
