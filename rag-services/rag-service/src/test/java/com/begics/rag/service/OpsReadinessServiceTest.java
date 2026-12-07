package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels.OpsReadinessState;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;

class OpsReadinessServiceTest {
  private final HealthEndpoint healthEndpoint = mock(HealthEndpoint.class);
  private final OpsReadinessService service = new OpsReadinessService(healthEndpoint);

  @Test
  void mapsOnlyExplicitHealthyAndKnownNotReadyStates() {
    assertThat(OpsReadinessService.stateFor("UP")).isEqualTo(OpsReadinessState.HEALTHY);
    assertThat(OpsReadinessService.stateFor("DEGRADED")).isEqualTo(OpsReadinessState.DEGRADED);
    assertThat(OpsReadinessService.stateFor("DOWN")).isEqualTo(OpsReadinessState.UNAVAILABLE);
    assertThat(OpsReadinessService.stateFor("OUT_OF_SERVICE")).isEqualTo(OpsReadinessState.UNAVAILABLE);
    assertThat(OpsReadinessService.stateFor("UNKNOWN")).isEqualTo(OpsReadinessState.UNKNOWN);
    assertThat(OpsReadinessService.stateFor("up")).isEqualTo(OpsReadinessState.UNKNOWN);
    assertThat(OpsReadinessService.stateFor(null)).isEqualTo(OpsReadinessState.UNKNOWN);
  }

  @Test
  void reportsUnknownWhenTheReadinessSignalIsMissingOrFails() {
    when(healthEndpoint.healthForPath("readiness")).thenReturn(null);
    assertThat(service.readiness().state()).isEqualTo(OpsReadinessState.UNKNOWN);
    verify(healthEndpoint).healthForPath("readiness");

    when(healthEndpoint.healthForPath("readiness")).thenThrow(new IllegalStateException("probe failed"));
    assertThat(service.readiness().state()).isEqualTo(OpsReadinessState.UNKNOWN);
  }

  @Test
  void includesTheTimeWhenTheSignalWasChecked() {
    when(healthEndpoint.healthForPath("readiness")).thenReturn(null);

    Instant before = Instant.now();
    var result = service.readiness();

    assertThat(result.checkedAt()).isBetween(before, Instant.now());
    assertThat(result.state()).isEqualTo(OpsReadinessState.UNKNOWN);
  }
}
