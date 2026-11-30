package com.begics.rag.service;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.stereotype.Component;

@Component
public class TextChunker {
  private final TokenTextSplitter splitter = TokenTextSplitter.builder()
      .withChunkSize(800)
      .withChunkOverlap(100)
      .withMinChunkSizeChars(350)
      .withMinChunkLengthToEmbed(0)
      .withKeepSeparator(true)
      .build();

  public List<IndexingChunk> split(String text) {
    if (text == null || text.isBlank()) {
      return List.of();
    }
    String normalized = text.lines()
        .map(String::strip)
        .filter(line -> !line.isEmpty())
        .collect(Collectors.joining("\n\n"));
    List<String> contents = splitter.split(Document.builder().text(normalized).build()).stream()
        .map(Document::getText)
        .toList();
    return java.util.stream.IntStream.range(0, contents.size())
        .mapToObj(index -> new IndexingChunk(index, contents.get(index)))
        .toList();
  }
}
