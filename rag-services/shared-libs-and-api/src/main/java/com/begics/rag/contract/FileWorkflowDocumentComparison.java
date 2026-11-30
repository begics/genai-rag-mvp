package com.begics.rag.contract;

import java.util.UUID;

public interface FileWorkflowDocumentComparison {
  ApiModels.DocumentCompareResponse compare(ApiModels.DocumentCompareRequest request, UUID workspaceId);
}
