package com.begics.rag.domain;

public record RetrievedChunk(String documentId, String source, int chunk, String content, double score,
                             Integer pageNumber, String searchContent) {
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
}
