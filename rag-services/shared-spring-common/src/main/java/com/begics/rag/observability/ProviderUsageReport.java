package com.begics.rag.observability;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProviderUsageReport(UUID runId, String suite, Totals totals, long unfinishedJobs,
    List<Entry> calls, int limit, int offset) {
  public record Totals(long calls, long inFlight, long failed, long unknownUsage, long unknownCost,
      long unknownRetries, Long inputTokens, Long outputTokens, BigDecimal estimatedChf,
      Long httpClientInvocations, long unknownHttpClientInvocations) {}

  public record Entry(UUID id, UUID runId, String suite, String operation, String model, Instant startedAt,
      Instant finishedAt, String outcome, Long inputTokens, Long outputTokens, String priceId, String currency,
      BigDecimal estimatedCost, String retryVisibility, Long httpClientInvocations) {}
}
