package com.begics.rag.domain;

public record RetrievedChunk(String documentId, String source, int chunk, String content, double score,
                             Integer pageNumber) {
  public RetrievedChunk(String documentId, String source, int chunk, String content, double score) {
    this(documentId, source, chunk, content, score, null);
  }
}
