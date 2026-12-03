package com.begics.rag.store;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;
import java.util.UUID;

/** Read-only vector/keyword search port used by the retrieval stage. */
public interface ChunkSearch {
  List<RetrievedChunk> search(UUID workspaceId, String query, float[] embedding, String embeddingModel, int limit);
  List<RetrievedChunk> search(UUID workspaceId, String query, float[] embedding, String embeddingModel,
      int limit, DocumentStore.DocumentFilter filter);
}
