package com.begics.rag.api;

import com.begics.rag.service.ProviderUsageReportService;
import com.begics.rag.observability.ProviderUsageReport;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/provider-usage")
public class ProviderUsageController {
  private final ProviderUsageReportService reports;

  public ProviderUsageController(ProviderUsageReportService reports) {
    this.reports = reports;
  }

  @GetMapping
  public ProviderUsageReport report(@RequestParam(required = false) UUID runId,
      @RequestParam(required = false) String suite, @RequestParam(defaultValue = "100") int limit,
      @RequestParam(defaultValue = "0") int offset) {
    try {
      return reports.report(runId, suite, limit, offset);
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid usage report parameters", exception);
    }
  }
}
