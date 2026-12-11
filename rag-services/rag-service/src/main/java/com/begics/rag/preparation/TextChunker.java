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
        for (String content : splitPreservingHeadings(page.text())) {
          chunks.add(new IndexingChunk(chunks.size(), content, page.pageNumber(), null, null));
        }
      }
      return List.copyOf(chunks);
    }
    List<String> contents = splitPreservingHeadings(normalized);
    return java.util.stream.IntStream.range(0, contents.size())
        .mapToObj(index -> new IndexingChunk(index, contents.get(index),
            pageForChunk(text, normalized, contents.get(index), contents.size(), layout, matchingText, matchingSpans),
            null, null))
        .toList();
  }

  private record PageText(String text, int pageNumber) {}

  private List<String> splitPreservingHeadings(String text) {
    String stripped = text.strip();
    if (stripped.isEmpty()) return List.of();
    List<String> tokenChunks = splitByTokens(stripped);
    List<Heading> headings = headings(stripped);
    if (headings.isEmpty()) return tokenChunks;
    int highestLevel = headings.stream().mapToInt(Heading::level).min().orElseThrow();
    List<String> sections = splitAtHeadings(stripped, headings, highestLevel);
    if (sections.size() <= 1) {
      if (tokenChunks.size() <= 1) return List.of(stripped);
      List<Heading> nestedHeadings = headings.stream()
          .filter(heading -> heading.level() > highestLevel)
          .toList();
      if (nestedHeadings.isEmpty()) return tokenChunks;
      int nestedLevel = nestedHeadings.stream().mapToInt(Heading::level).min().orElseThrow();
      sections = splitAtHeadings(stripped, nestedHeadings, nestedLevel);
      if (sections.size() <= 1) return tokenChunks;
    }
    return sections.stream()
        .flatMap(section -> splitPreservingHeadings(section).stream())
        .toList();
  }

  private List<String> splitByTokens(String text) {
    return splitter.split(Document.builder().text(text).build()).stream()
        .map(Document::getText)
        .toList();
  }

  private static List<String> splitAtHeadings(
      String text, List<Heading> headings, int headingLevel) {
    List<Integer> boundaries = headings.stream()
        .filter(heading -> heading.level() == headingLevel)
        .map(Heading::start)
        .toList();
    List<String> sections = new ArrayList<>(boundaries.size() + 1);
    int start = 0;
    for (int boundary : boundaries) {
      String section = text.substring(start, boundary).strip();
      if (!section.isEmpty()) sections.add(section);
      start = boundary;
    }
    String remainder = text.substring(start).strip();
    if (!remainder.isEmpty()) sections.add(remainder);
    return List.copyOf(sections);
  }

  private static List<Heading> headings(String markdown) {
    List<Heading> headings = new ArrayList<>();
    Character fenceMarker = null;
    int fenceLength = 0;
    int lineStart = 0;
    while (lineStart < markdown.length()) {
      int next = markdown.indexOf('\n', lineStart);
      int lineEnd = next < 0 ? markdown.length() : next;
      String line = markdown.substring(lineStart, lineEnd);
      int indentation = 0;
      while (indentation < line.length() && indentation < 4 && line.charAt(indentation) == ' ') {
        indentation++;
      }
      if (indentation <= 3 && fenceMarker == null) {
        int markerEnd = indentation;
        char marker = markerEnd < line.length() ? line.charAt(markerEnd) : 0;
        if ((marker == '`' || marker == '~')) {
          while (markerEnd < line.length() && line.charAt(markerEnd) == marker) markerEnd++;
          if (markerEnd - indentation >= 3) {
            fenceMarker = marker;
            fenceLength = markerEnd - indentation;
          }
        }
        int headingEnd = headingMarkerEnd(markdown, lineStart, lineEnd);
        if (markerEnd == indentation && headingEnd > lineStart) {
          int markerStart = headingEnd - (headingEnd - lineStart);
          while (markerStart < headingEnd && markdown.charAt(markerStart) == ' ') markerStart++;
          headings.add(new Heading(lineStart, headingEnd - markerStart));
        }
      } else if (fenceMarker != null && indentation <= 3) {
        char marker = fenceMarker;
        int markerEnd = indentation;
        while (markerEnd < line.length() && line.charAt(markerEnd) == marker) markerEnd++;
        if (markerEnd - indentation >= fenceLength && line.substring(markerEnd).isBlank()) {
          fenceMarker = null;
          fenceLength = 0;
        }
      }
      lineStart = next < 0 ? markdown.length() : next + 1;
    }
    return List.copyOf(headings);
  }

  private record Heading(int start, int level) {}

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
