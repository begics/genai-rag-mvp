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
    Double helpfulPercent = counts.total() == 0 ? null : 100.0 * counts.helpful() / counts.total();
    return new Metrics(from, until, new Feedback(helpfulPercent, counts.helpful(), counts.total()),
        new Unavailable("Per-query provider costs are not attributed to workspaces or queries."),
        new Speed(queries.medianMs(), queries.p95Ms(), queries.completed()),
        new Answered(queries.total() == 0 ? null : 100.0 * queries.completed() / queries.total(),
            queries.completed(), queries.total()));
  }

  public record Feedback(Double helpfulPercent, long helpful, long sampleSize) {}
  public record Unavailable(String reason) {}
  public record Speed(Double medianMs, Double p95Ms, long sampleSize) {}
  public record Answered(Double completedPercent, long completed, long sampleSize) {}
  public record Metrics(Instant from, Instant until, Feedback feedback, Unavailable cost,
                        Speed speed, Answered answered) {}
}
