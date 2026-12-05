package com.begics.rag.retrieval;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;

public record RetrievalResult(List<RetrievedChunk> chunks, int uniqueCandidateCount,
                              Long searchDurationMs, Long rerankDurationMs) {
  public RetrievalResult(List<RetrievedChunk> chunks, int uniqueCandidateCount) {
    this(chunks, uniqueCandidateCount, null, null);
  }
  public RetrievalResult {
    chunks = List.copyOf(chunks);
  }
}
