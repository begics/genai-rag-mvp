package com.begics.rag.api;

import com.begics.rag.contract.ApiModels.OpsReadinessResponse;
import com.begics.rag.service.OpsReadinessService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OpsReadinessController {
  private final OpsReadinessService readiness;

  public OpsReadinessController(OpsReadinessService readiness) {
    this.readiness = readiness;
  }

  @GetMapping("/api/ops/readiness")
  public OpsReadinessResponse readiness() {
    return readiness.readiness();
  }
}
