package com.begics.rag.domain;

/**
 * One retrieved passage. {@code before} and {@code after} hold the neighbouring passages of the same document when
 * neighbours are added for the answer context (empty otherwise); citations and excerpts use {@code content} only.
 * {@code replaced}: its document is marked as replaced by a newer version.
 */
public record RetrievedChunk(String documentId, String source, int chunk, String content, double score,
                             Integer pageNumber, String searchContent, String before, String after,
                             boolean replaced) {
  public RetrievedChunk {
    before = before == null ? "" : before;
    after = after == null ? "" : after;
  }

  public RetrievedChunk(String documentId, String source, int chunk, String content, double score,
                        Integer pageNumber, String searchContent, String before, String after) {
    this(documentId, source, chunk, content, score, pageNumber, searchContent, before, after, false);
  }

  public RetrievedChunk(String documentId, String source, int chunk, String content, double score,
                        Integer pageNumber, String searchContent) {
    this(documentId, source, chunk, content, score, pageNumber, searchContent, "", "");
  }

  public RetrievedChunk(String documentId, String source, int chunk, String content, double score,
      Integer pageNumber) {
    this(documentId, source, chunk, content, score, pageNumber, null);
  }

  public RetrievedChunk(String documentId, String source, int chunk, String content, double score) {
    this(documentId, source, chunk, content, score, null, null);
  }

  public String searchableContent() {
    return searchContent == null || searchContent.isBlank()
        ? content
        : content + "\n\n" + searchContent.strip();
  }

  /** The passage with its neighbours, as the answer model reads it. */
  public String contextContent() {
    StringBuilder text = new StringBuilder();
    if (!before.isBlank()) text.append(before.strip()).append('\n');
    text.append(content);
    if (!after.isBlank()) text.append('\n').append(after.strip());
    return text.toString();
  }

  public RetrievedChunk withScore(double newScore) {
    return new RetrievedChunk(documentId, source, chunk, content, newScore, pageNumber, searchContent, before, after,
        replaced);
  }

  public RetrievedChunk withNeighbours(String newBefore, String newAfter) {
    return new RetrievedChunk(documentId, source, chunk, content, score, pageNumber, searchContent, newBefore, newAfter,
        replaced);
  }
}
