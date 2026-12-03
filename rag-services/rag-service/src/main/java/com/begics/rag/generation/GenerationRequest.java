package com.begics.rag.generation;

import com.begics.rag.domain.RetrievedChunk;

import java.util.List;
import java.util.UUID;

/** Input of the Generation stage: the user question, its instruction prefix and the retrieved context. */
public record GenerationRequest(String question, String instruction, UUID workspaceId, List<RetrievedChunk> chunks) {
  public GenerationRequest {
    chunks = List.copyOf(chunks);
  }
}
