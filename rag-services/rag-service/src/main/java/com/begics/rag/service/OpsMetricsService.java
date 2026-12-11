package com.begics.rag.service;

import com.begics.rag.store.OpsMetricsStore;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OpsMetricsService {
  private final OpsMetricsStore store;
  private final Clock clock;

  @Autowired
  public OpsMetricsService(OpsMetricsStore store) {
    this(store, Clock.systemUTC());
  }

  OpsMetricsService(OpsMetricsStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  public Metrics metrics(UUID workspaceId, int days) {
    if (days < 1 || days > 90) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Period must be between 1 and 90 days");
    }
    Instant until = clock.instant();
    Instant from = until.minus(days, ChronoUnit.DAYS);
    var counts = store.feedback(workspaceId, from, until);
    var queries = store.queries(workspaceId, from, until);
    var costs = store.costs(workspaceId, from, until);
    var quality = store.quality(workspaceId, from, until);
    Double helpfulPercent = counts.total() == 0 ? null : 100.0 * counts.helpful() / counts.total();
    return new Metrics(from, until, new Feedback(helpfulPercent, counts.helpful(), counts.total()),
        new Cost(costs.medianChf(), costs.meanChf(), costs.knownTotalChf(), costs.pricedQueries(),
            costs.queries(), costs.calls(), costs.unpricedCalls()),
        new Speed(queries.medianMs(), queries.p95Ms(), queries.completed()),
        new Answered(queries.total() == 0 ? null : 100.0 * queries.completed() / queries.total(),
            queries.completed(), queries.total()),
        new Quality(quality.sampleSize(), quality.relevance(), quality.groundedness(),
            quality.citationSupport(), quality.inputTokens(), quality.outputTokens()));
  }

  public record Feedback(Double helpfulPercent, long helpful, long sampleSize) {}
  /**
   * Estimated CHF per query from the provider price table, not an invoice. Median and mean cover only
   * fully priced queries; the known total also includes the priced calls of partially priced queries.
   */
  public record Cost(java.math.BigDecimal medianChf, java.math.BigDecimal meanChf,
                     java.math.BigDecimal knownTotalChf, long pricedQueries, long sampleSize,
                     long calls, long unpricedCalls) {}
  public record Speed(Double medianMs, Double p95Ms, long sampleSize) {}
  public record Answered(Double completedPercent, long completed, long sampleSize) {}
  public record Quality(long sampleSize, Double relevance, Double groundedness,
                        Double citationSupport, long inputTokens, long outputTokens) {}
  public record Metrics(Instant from, Instant until, Feedback feedback, Cost cost,
                        Speed speed, Answered answered, Quality quality) {}
}
