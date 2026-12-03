package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

public class TextChunker {
  public static final int DEFAULT_CHUNK_SIZE = 800;
  public static final int DEFAULT_CHUNK_OVERLAP = 100;

  private final TokenTextSplitter splitter;

  public TextChunker() {
    this(DEFAULT_CHUNK_SIZE, DEFAULT_CHUNK_OVERLAP);
  }

  public TextChunker(int chunkSize, int chunkOverlap) {
    if (chunkSize < 1) {
      throw new IllegalArgumentException("Chunk size must be positive");
    }
    if (chunkOverlap < 0 || chunkOverlap >= chunkSize) {
      throw new IllegalArgumentException("Chunk overlap must be non-negative and smaller than chunk size");
    }
    this.splitter = TokenTextSplitter.builder()
        .withChunkSize(chunkSize)
        .withChunkOverlap(chunkOverlap)
        .withMinChunkSizeChars(350)
        .withMinChunkLengthToEmbed(0)
        .withKeepSeparator(true)
        .build();
  }

  public List<IndexingChunk> split(String text) {
    if (text == null || text.isBlank()) {
      return List.of();
    }
    String normalized = normalizePreservingMarkdown(text);
    if (normalized.isEmpty()) {
      return List.of();
    }
    List<String> contents = splitter.split(Document.builder().text(normalized).build()).stream()
        .map(Document::getText)
        .toList();
    return java.util.stream.IntStream.range(0, contents.size())
        .mapToObj(index -> new IndexingChunk(index, contents.get(index)))
        .toList();
  }

  private static String normalizePreservingMarkdown(String text) {
    StringBuilder out = new StringBuilder(text.length());
    boolean previousWasBlank = false;
    for (String rawLine : text.split("\\R", -1)) {
      String line = rawLine.stripTrailing();
      if (line.isBlank()) {
        if (!out.isEmpty()) {
          previousWasBlank = true;
        }
        continue;
      }
      if (!out.isEmpty()) {
        out.append(previousWasBlank ? "\n\n" : "\n");
      }
      out.append(line);
      previousWasBlank = false;
    }
    return out.toString().strip();
  }
}
