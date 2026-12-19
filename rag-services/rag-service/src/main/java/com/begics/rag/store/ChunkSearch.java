package com.begics.rag.store;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;
import java.util.UUID;

/** Read-only vector/keyword search port used by the retrieval stage. */
public interface ChunkSearch {
  List<RetrievedChunk> search(UUID workspaceId, String query, float[] embedding, String embeddingModel, int limit);
  List<RetrievedChunk> search(UUID workspaceId, String query, float[] embedding, String embeddingModel,
      int limit, DocumentStore.DocumentFilter filter);

  /**
   * The passages within {@code radius} chunk numbers of each given passage, in the same documents of the workspace,
   * keyed by {@code documentId + ":" + chunk}. Unknown documents or chunk numbers are simply absent.
   */
  default java.util.Map<String, String> neighbours(UUID workspaceId, List<RetrievedChunk> passages, int radius) {
    return java.util.Map.of();
  }
}
