package com.begics.rag.preparation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TextChunkerConfiguration {
  @Bean
  TextChunker textChunker(
      @Value("${app.chunking.chunk-size:800}") int chunkSize,
      @Value("${app.chunking.chunk-overlap:100}") int chunkOverlap) {
    return new TextChunker(chunkSize, chunkOverlap);
  }
}
