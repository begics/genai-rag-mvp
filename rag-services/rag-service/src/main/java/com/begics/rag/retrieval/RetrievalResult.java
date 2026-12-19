package com.begics.rag.retrieval;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;

/** The passages for generation; {@code correction} is set when the evidence was checked (corrective retrieval). */
public record RetrievalResult(List<RetrievedChunk> chunks, int uniqueCandidateCount,
                              Long searchDurationMs, Long rerankDurationMs, RetrievalCorrection correction) {
  public RetrievalResult(List<RetrievedChunk> chunks, int uniqueCandidateCount) {
    this(chunks, uniqueCandidateCount, null, null, null);
  }

  public RetrievalResult(List<RetrievedChunk> chunks, int uniqueCandidateCount,
                         Long searchDurationMs, Long rerankDurationMs) {
    this(chunks, uniqueCandidateCount, searchDurationMs, rerankDurationMs, null);
  }

  public RetrievalResult {
    chunks = List.copyOf(chunks);
  }
}
