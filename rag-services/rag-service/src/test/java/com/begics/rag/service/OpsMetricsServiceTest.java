package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.begics.rag.store.OpsMetricsStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class OpsMetricsServiceTest {
  private final OpsMetricsStore store = mock(OpsMetricsStore.class);
  private final Instant now = Instant.parse("2026-01-08T00:00:00Z");
  private final OpsMetricsService service = new OpsMetricsService(store, Clock.fixed(now, ZoneOffset.UTC));

  @Test
  void reportsFeedbackSpeedAndEstimatedCostForTheRequestedPeriod() {
    UUID workspace = UUID.randomUUID();
    Instant from = Instant.parse("2026-01-01T00:00:00Z");
    when(store.feedback(workspace, from, now)).thenReturn(new OpsMetricsStore.FeedbackCounts(4, 3));
    when(store.queries(workspace, from, now)).thenReturn(new OpsMetricsStore.QueryCounts(4, 3, 100.0, 200.0));
    when(store.costs(workspace, from, now)).thenReturn(new OpsMetricsStore.QueryCosts(
        4, 3, 9, 1, new java.math.BigDecimal("0.0002"), new java.math.BigDecimal("0.0003"),
        new java.math.BigDecimal("0.0010")));
    var result = service.metrics(workspace, 7);
    assertThat(result.from()).isEqualTo(from);
    assertThat(result.feedback().helpfulPercent()).isEqualTo(75.0);
    assertThat(result.feedback().sampleSize()).isEqualTo(4);
    assertThat(result.cost().medianChf()).isEqualByComparingTo("0.0002");
    assertThat(result.cost().pricedQueries()).isEqualTo(3);
    assertThat(result.cost().sampleSize()).isEqualTo(4);
    assertThat(result.cost().unpricedCalls()).isEqualTo(1);
    assertThat(result.speed().medianMs()).isEqualTo(100.0);
    assertThat(result.speed().p95Ms()).isEqualTo(200.0);
    assertThat(result.answered().completedPercent()).isEqualTo(75.0);
  }

  @Test
  void handlesEmptySamplesAndRejectsUnboundedPeriods() {
    UUID workspace = UUID.randomUUID();
    when(store.feedback(workspace, Instant.parse("2026-01-01T00:00:00Z"), now))
        .thenReturn(new OpsMetricsStore.FeedbackCounts(0, 0));
    when(store.queries(workspace, Instant.parse("2026-01-01T00:00:00Z"), now))
        .thenReturn(new OpsMetricsStore.QueryCounts(0, 0, null, null));
    when(store.costs(workspace, Instant.parse("2026-01-01T00:00:00Z"), now))
        .thenReturn(new OpsMetricsStore.QueryCosts(0, 0, 0, 0, null, null, java.math.BigDecimal.ZERO));
    assertThat(service.metrics(workspace, 7).feedback().helpfulPercent()).isNull();
    assertThat(service.metrics(workspace, 7).answered().completedPercent()).isNull();
    assertThatThrownBy(() -> service.metrics(workspace, 0)).isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(() -> service.metrics(workspace, 91)).isInstanceOf(ResponseStatusException.class);
  }
}
