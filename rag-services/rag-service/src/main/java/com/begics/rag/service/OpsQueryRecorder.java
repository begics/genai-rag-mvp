package com.begics.rag.service;

import com.begics.rag.store.OpsMetricsStore;
import com.begics.rag.observability.QueryDiagnosticContext;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class OpsQueryRecorder {
  private static final Logger log = LoggerFactory.getLogger(OpsQueryRecorder.class);
  private final OpsMetricsStore store;

  public OpsQueryRecorder(OpsMetricsStore store) {
    this.store = store;
  }

  public <T> T measure(UUID workspace, Supplier<T> query) {
    long started = System.nanoTime();
    boolean succeeded = false;
    Throwable queryFailure = null;
    try (var diagnostic = QueryDiagnosticContext.open()) {
      try {
        T result = query.get();
        succeeded = true;
        return result;
      } catch (RuntimeException | Error failure) {
        queryFailure = failure;
        throw failure;
      } finally {
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        try {
          store.record(workspace, elapsedMs, succeeded, diagnostic.diagnosticId(),
              diagnostic.failureStage(queryFailure), diagnostic.failureStageDurationMs(queryFailure),
              diagnostic.queryId());
        } catch (DataAccessException failure) {
          log.error("Could not record an Ops query measurement; reported metrics will be incomplete", failure);
        }
      }
    }
  }

  @Scheduled(fixedDelay = 3600000)
  public void deleteExpired() {
    store.deleteExpired();
  }
}
