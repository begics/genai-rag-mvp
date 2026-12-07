package com.begics.rag.service;

import com.begics.rag.contract.ApiModels.OpsReadinessResponse;
import com.begics.rag.contract.ApiModels.OpsReadinessState;
import java.time.Instant;
import org.springframework.boot.health.actuate.endpoint.HealthDescriptor;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.stereotype.Service;

@Service
public class OpsReadinessService {
  private final HealthEndpoint healthEndpoint;

  public OpsReadinessService(HealthEndpoint healthEndpoint) {
    this.healthEndpoint = healthEndpoint;
  }

  public OpsReadinessResponse readiness() {
    OpsReadinessState state;
    try {
      HealthDescriptor readiness = healthEndpoint.healthForPath("readiness");
      state = stateFor(readiness == null ? null : readiness.getStatus().getCode());
    } catch (RuntimeException exception) {
      state = OpsReadinessState.UNKNOWN;
    }
    return new OpsReadinessResponse(state, Instant.now());
  }

  static OpsReadinessState stateFor(String status) {
    if (status == null) return OpsReadinessState.UNKNOWN;
    return switch (status) {
      case "UP" -> OpsReadinessState.HEALTHY;
      case "DEGRADED" -> OpsReadinessState.DEGRADED;
      case "DOWN", "OUT_OF_SERVICE" -> OpsReadinessState.UNAVAILABLE;
      default -> OpsReadinessState.UNKNOWN;
    };
  }
}
