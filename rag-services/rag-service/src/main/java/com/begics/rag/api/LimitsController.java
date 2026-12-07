package com.begics.rag.api;

import com.begics.rag.failure.DemoLimits;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LimitsController {
  private final DemoLimits limits;

  public LimitsController(DemoLimits limits) {
    this.limits = limits;
  }

  @GetMapping("/api/limits")
  public DemoLimits limits() {
    return limits;
  }
}
