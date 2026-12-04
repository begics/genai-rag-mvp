package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.domain.DocumentLayout;
import java.util.ArrayList;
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
    return split(text, null);
  }

  public List<IndexingChunk> split(String text, DocumentLayout layout) {
    if (text == null || text.isBlank()) {
      return List.of();
    }
    String normalized = normalizePreservingMarkdown(text);
    if (normalized.isEmpty()) {
      return List.of();
    }
    boolean matchingText = layout != null && layout.pageTextHash() != null
        && originalMatches(text, layout);
    boolean matchingSpans = matchingText && !layout.pageSpans().isEmpty();
    List<PageText> pages = pageTexts(text, normalized, layout, matchingSpans);
    if (!pages.isEmpty()) {
      List<IndexingChunk> chunks = new ArrayList<>();
      for (PageText page : pages) {
        for (Document document : splitter.split(Document.builder().text(page.text()).build())) {
          chunks.add(new IndexingChunk(chunks.size(), document.getText(), page.pageNumber(), null, null));
        }
      }
      return List.copyOf(chunks);
    }
    List<String> contents = splitter.split(Document.builder().text(normalized).build()).stream()
        .map(Document::getText)
        .toList();
    return java.util.stream.IntStream.range(0, contents.size())
        .mapToObj(index -> new IndexingChunk(index, contents.get(index),
            pageForChunk(text, normalized, contents.get(index), contents.size(), layout, matchingText, matchingSpans),
            null, null))
        .toList();
  }

  private record PageText(String text, int pageNumber) {}

  private static boolean originalMatches(String text, DocumentLayout layout) {
    return DocumentLayout.textHash(text).equals(layout.pageTextHash());
  }

  private static List<PageText> pageTexts(
      String original, String markdown, DocumentLayout layout, boolean matchingSpans) {
    if (layout == null || layout.physicalPages() == null || layout.physicalPages() == 1
        || !original.equals(markdown) || !matchingSpans) return List.of();
    int[] locations = new int[markdown.length()];
    for (DocumentLayout.PageSpan span : layout.pageSpans()) {
      if (span.end() > locations.length) return List.of();
      java.util.Arrays.fill(locations, span.start(), span.end(), span.pageNumber());
    }
    List<PageText> result = new ArrayList<>();
    int currentPage = 0;
    int blockStart = 0;
    for (int lineStart = 0; lineStart < markdown.length();) {
      int next = markdown.indexOf('\n', lineStart);
      int lineEnd = next < 0 ? markdown.length() : next;
      int headingEnd = headingMarkerEnd(markdown, lineStart, lineEnd);
      int page = 0;
      for (int i = lineStart; i < lineEnd; i++) {
        char character = markdown.charAt(i);
        if (Character.isWhitespace(character) || character == '#' && i < headingEnd && locations[i] == 0) continue;
        if (locations[i] == 0 || page != 0 && page != locations[i]) return List.of();
        page = locations[i];
      }
      if (page != 0) {
        if (currentPage != 0 && currentPage != page) {
          String block = markdown.substring(blockStart, lineStart).strip();
          if (!block.isEmpty()) result.add(new PageText(block, currentPage));
          blockStart = lineStart;
        }
        currentPage = page;
      }
      lineStart = next < 0 ? markdown.length() : next + 1;
    }
    String block = markdown.substring(blockStart).strip();
    if (currentPage == 0 || block.isEmpty()) return List.of();
    result.add(new PageText(block, currentPage));
    return List.copyOf(result);
  }

  private static Integer pageForChunk(
      String original, String normalized, String chunk, int chunkCount, DocumentLayout layout,
      boolean matchingText, boolean matchingSpans) {
    if (layout == null || layout.physicalPages() == null) return null;
    if (layout.physicalPages() == 1) return matchingText ? 1 : null;
    if (!original.equals(normalized) || !matchingSpans
        || (long) normalized.length() * chunkCount > 30_000_000L) return null;
    int start = normalized.indexOf(chunk);
    if (start < 0 || normalized.indexOf(chunk, start + 1) >= 0) return null;
    int end = start + chunk.length();
    int spanIndex = 0;
    Integer page = null;
    int lineStart = normalized.lastIndexOf('\n', start - 1) + 1;
    int nextLine = normalized.indexOf('\n', lineStart);
    int lineEnd = nextLine < 0 ? normalized.length() : nextLine;
    int headingEnd = headingMarkerEnd(normalized, lineStart, lineEnd);
    for (int i = start; i < end; i++) {
      if (i > lineEnd) {
        lineStart = lineEnd + 1;
        nextLine = normalized.indexOf('\n', lineStart);
        lineEnd = nextLine < 0 ? normalized.length() : nextLine;
        headingEnd = headingMarkerEnd(normalized, lineStart, lineEnd);
      }
      char character = normalized.charAt(i);
      if (Character.isWhitespace(character)) continue;
      while (spanIndex < layout.pageSpans().size() && layout.pageSpans().get(spanIndex).end() <= i) {
        spanIndex++;
      }
      if (spanIndex >= layout.pageSpans().size()) {
        if (character == '#' && i < headingEnd) continue;
        return null;
      }
      DocumentLayout.PageSpan span = layout.pageSpans().get(spanIndex);
      if (span.start() > i) {
        if (character == '#' && i < headingEnd) continue;
        return null;
      }
      if (span.end() > normalized.length()) return null;
      if (page != null && page != span.pageNumber()) return null;
      page = span.pageNumber();
    }
    return page;
  }

  private static int headingMarkerEnd(String markdown, int lineStart, int lineEnd) {
    int position = lineStart;
    while (position < lineEnd && position - lineStart < 3 && markdown.charAt(position) == ' ') position++;
    int firstMarker = position;
    while (position < lineEnd && position - firstMarker < 6 && markdown.charAt(position) == '#') position++;
    if (position == firstMarker || position < lineEnd && markdown.charAt(position) != ' '
        && markdown.charAt(position) != '\t') return lineStart;
    return position;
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
