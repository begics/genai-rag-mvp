package com.begics.rag.quality;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class QualityEvaluationProperties {
  private final boolean enabled;
  private final String workspaceIds;
  private final int samplePercent;
  private final int maxPerDay;
  private final int batchSize;
  private final String internalToken;

  public QualityEvaluationProperties(
      @Value("${rag.quality-agent.enabled:false}") boolean enabled,
      @Value("${rag.quality-agent.workspace-ids:}") String workspaceIds,
      @Value("${rag.quality-agent.sample-percent:1}") int samplePercent,
      @Value("${rag.quality-agent.max-per-day:10}") int maxPerDay,
      @Value("${rag.quality-agent.batch-size:100}") int batchSize,
      @Value("${rag.quality-agent.internal-token:}") String internalToken) {
    this.enabled = enabled;
    this.workspaceIds = workspaceIds == null ? "" : workspaceIds.strip();
    this.samplePercent = samplePercent;
    this.maxPerDay = maxPerDay;
    this.batchSize = batchSize;
    this.internalToken = internalToken == null ? "" : internalToken.strip();
    if (samplePercent < 0 || samplePercent > 100) {
      throw new IllegalArgumentException("RAG_QUALITY_AGENT_SAMPLE_PERCENT must be between 0 and 100");
    }
    if (maxPerDay < 1 || maxPerDay > 1000) {
      throw new IllegalArgumentException("RAG_QUALITY_AGENT_MAX_PER_DAY must be between 1 and 1000");
    }
    if (batchSize < 1 || batchSize > 500) {
      throw new IllegalArgumentException("RAG_QUALITY_AGENT_BATCH_SIZE must be between 1 and 500");
    }
    if (enabled && !this.workspaceIds.isBlank() && this.internalToken.isBlank()) {
      throw new IllegalArgumentException("RAG_QUALITY_AGENT_INTERNAL_TOKEN must be configured when evaluation is enabled");
    }
    allowedWorkspaceIds();
  }

  public boolean enabled() {
    return enabled;
  }

  public List<UUID> allowedWorkspaceIds() {
    if (workspaceIds.isBlank()) {
      return List.of();
    }
    return Arrays.stream(workspaceIds.split(","))
        .map(String::strip)
        .filter(value -> !value.isEmpty())
        .map(UUID::fromString)
        .distinct()
        .toList();
  }

  public int samplePercent() {
    return samplePercent;
  }

  public int maxPerDay() {
    return maxPerDay;
  }

  public int batchSize() {
    return batchSize;
  }

  public String internalToken() {
    return internalToken;
  }
}