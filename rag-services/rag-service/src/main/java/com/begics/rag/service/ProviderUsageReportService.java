package com.begics.rag.service;

import com.begics.rag.store.ProviderUsageStore;
import com.begics.rag.observability.ProviderUsageReport;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ProviderUsageReportService {
  private final ProviderUsageStore store;

  public ProviderUsageReportService(ProviderUsageStore store) {
    this.store = store;
  }

  public ProviderUsageReport report(UUID runId, String suite, int limit, int offset) {
    if ((suite != null && !suite.matches("[a-z0-9][a-z0-9-]{0,63}"))
        || limit < 1 || limit > 1000 || offset < 0) {
      throw new IllegalArgumentException("Invalid usage report parameters");
    }
    return store.report(runId, suite, limit, offset);
  }
}
