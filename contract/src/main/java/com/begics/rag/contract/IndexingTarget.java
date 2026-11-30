package com.begics.rag.contract;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public interface IndexingTarget {
  record IndexChunksRequest(
      @NotBlank @Size(max = 500) String source,
      @NotNull @Size(min = 1, max = 1_024) List<@NotBlank @Size(max = 10_000) String> chunks,
      @NotNull UUID workspaceId,
      UUID documentId) {}

  record IndexingResult(String documentId, int chunks) {}

  record ReindexRequest(@NotNull UUID workspaceId) {}

  record ReindexResult(int chunksEmbedded) {}

  IndexingResult indexChunks(IndexChunksRequest request);

  ReindexResult reindexMissingEmbeddings(ReindexRequest request);
}
