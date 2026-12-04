package com.begics.rag.retrieval;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;

public record RetrievalResult(List<RetrievedChunk> chunks, int uniqueCandidateCount) {
  public RetrievalResult {
    chunks = List.copyOf(chunks);
  }
}
