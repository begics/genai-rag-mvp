package com.begics.rag.api;

import com.begics.rag.failure.DocumentLimits;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LimitsController {
  private final DocumentLimits limits;

  public LimitsController(DocumentLimits limits) {
    this.limits = limits;
  }

  @GetMapping("/api/limits")
  public DocumentLimits limits() {
    return limits;
  }
}
