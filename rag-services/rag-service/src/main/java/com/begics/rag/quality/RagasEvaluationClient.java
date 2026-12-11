package com.begics.rag.quality;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public interface RagasEvaluationClient {
  JsonNode start(UUID workspaceId, String dataset, List<JsonNode> records);

  JsonNode list(UUID workspaceId);

  JsonNode get(UUID workspaceId, UUID jobId);
}
