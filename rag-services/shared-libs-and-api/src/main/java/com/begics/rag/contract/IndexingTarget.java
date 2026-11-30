package com.begics.rag.contract;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import java.util.List;

public interface IndexingTarget {
  record IndexDocumentRequest(
      @NotBlank @Size(max = 500) String source,
      @NotNull UUID workspaceId,
      @NotNull UUID indexingJobId) {}

  record IndexingResult(String documentId, int chunks) {}

  record IndexingChunk(
      int sequence, @NotBlank String content, Integer pageNumber, Long startTimeMillis, Long endTimeMillis) {
    public IndexingChunk(int sequence, String content) {
      this(sequence, content, null, null, null);
    }
  }

  record IndexingChunkArtifact(
      @NotNull UUID workspaceId,
      @NotNull UUID indexingJobId,
      @NotNull List<IndexingChunk> chunks) {}

  record ReindexRequest(@NotNull UUID workspaceId) {}

  record ReindexResult(int chunksEmbedded) {}

  IndexingResult indexDocument(IndexDocumentRequest request);

  ReindexResult reindexMissingEmbeddings(ReindexRequest request);
}
