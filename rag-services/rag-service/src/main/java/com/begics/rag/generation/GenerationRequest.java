package com.begics.rag.generation;

import com.begics.rag.domain.RetrievedChunk;

import java.util.List;
import java.util.UUID;

/** Input of the Generation stage: the user question, its assistant mode and the retrieved context. */
public record GenerationRequest(String question, String assistantMode, UUID workspaceId,
                                List<RetrievedChunk> chunks, String chatModel, String promptVersion,
                                Long searchDurationMs, Long rerankDurationMs) {
  public GenerationRequest(String question, String assistantMode, UUID workspaceId,
      List<RetrievedChunk> chunks, String chatModel, String promptVersion) {
    this(question, assistantMode, workspaceId, chunks, chatModel, promptVersion, null, null);
  }
  public GenerationRequest(String question, String assistantMode, UUID workspaceId,
      List<RetrievedChunk> chunks, String chatModel) {
    this(question, assistantMode, workspaceId, chunks, chatModel, null, null, null);
  }
  public GenerationRequest(String question, String assistantMode, UUID workspaceId, List<RetrievedChunk> chunks) {
    this(question, assistantMode, workspaceId, chunks, null, null, null, null);
  }
  public GenerationRequest {
    chunks = List.copyOf(chunks);
  }
}
