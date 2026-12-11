package com.begics.rag.preparation;

import com.begics.rag.model.StructuredChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration
class ChunkEnrichmentConfiguration {
  @Bean
  ChunkEnricher chunkEnricher(
      ObjectProvider<StructuredChatModel> chatProvider,
      ObjectMapper objectMapper,
      @Value("${rag.enrichment.enabled:false}") boolean enabled,
      @Value("${rag.enrichment.max-chunks:100}") int maxChunks,
      @Value("${rag.enrichment.context-chunks:1}") int contextChunks,
      @Value("${rag.enrichment.passes:2}") int passes) {
    if (!enabled) {
      return ChunkEnricher.disabled();
    }
    StructuredChatModel chat = chatProvider.getIfAvailable();
    if (chat == null) {
      throw new IllegalStateException(
          "RAG_ENRICHMENT_ENABLED requires a configured provider with structured chat support");
    }
    return new StructuredChunkEnricher(chat, objectMapper, maxChunks, contextChunks, passes);
  }
}
