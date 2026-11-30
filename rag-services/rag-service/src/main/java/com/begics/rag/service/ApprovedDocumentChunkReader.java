package com.begics.rag.service;

import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import java.util.UUID;

@FunctionalInterface
public interface ApprovedDocumentChunkReader {
  IndexingChunkArtifact readApprovedChunks(UUID workspaceId, UUID indexingJobId);
}
