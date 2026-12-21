package com.begics.rag.api;

import com.begics.rag.audit.AuditTrail;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The audit trail for full-access accounts (the route is not in ApiAccessPolicy's signed-in lists). */
@RestController
@RequestMapping("/api/ops/audit")
public class AuditController {
  private final AuditTrail trail;

  public AuditController(AuditTrail trail) {
    this.trail = trail;
  }

  @GetMapping
  public Map<String, Object> audit(@RequestParam(defaultValue = "100") int limit) {
    AuditTrail.Verification verification = trail.verify();
    List<AuditTrail.Event> events = trail.recent(limit);
    return Map.of("verification", verification, "events", events);
  }
}
