package com.begics.rag.observability;

import java.util.UUID;

public interface ProviderUsageRecorder {
  UUID start(String operation, String model, boolean retriesVisible);
  void finish(UUID id, boolean success, Long inputTokens, Long outputTokens, Long httpClientInvocations);
}
