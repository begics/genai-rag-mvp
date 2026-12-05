package com.begics.rag.observability;

import java.util.UUID;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Carries a successfully persisted generation diagnostic within one synchronous query execution. */
public final class QueryDiagnosticContext implements AutoCloseable {
  private static final ThreadLocal<QueryDiagnosticContext> CURRENT = new ThreadLocal<>();
  private final QueryDiagnosticContext previous;
  private final UUID queryId = UUID.randomUUID();
  private UUID diagnosticId;
  private String failureStage;
  private Long failureStageDurationMs;
  private Throwable stageFailure;
  private Long plannerDurationMs;
  private String plannerModelId;

  private QueryDiagnosticContext(QueryDiagnosticContext previous) {
    this.previous = previous;
  }

  public static QueryDiagnosticContext open() {
    var context = new QueryDiagnosticContext(CURRENT.get());
    CURRENT.set(context);
    return context;
  }

  public static void recorded(UUID diagnosticId) {
    var context = CURRENT.get();
    if (context != null) context.diagnosticId = diagnosticId;
  }

  /** Identifies this query execution; provider calls made while it is current are attributed to it. */
  public UUID queryId() {
    return queryId;
  }

  public static UUID currentQueryId() {
    var context = CURRENT.get();
    return context == null ? null : context.queryId;
  }

  public UUID diagnosticId() {
    return diagnosticId;
  }

  public static void plannerCompleted(String modelId, long durationMs) {
    var context = CURRENT.get();
    if (context != null) {
      context.plannerModelId = modelId == null || modelId.isBlank() ? null : modelId;
      context.plannerDurationMs = durationMs;
    }
  }

  public static Long currentPlannerDurationMs() {
    var context = CURRENT.get();
    return context == null ? null : context.plannerDurationMs;
  }

  public static String currentPlannerModelId() {
    var context = CURRENT.get();
    return context == null ? null : context.plannerModelId;
  }

  public static <T> T stage(String stage, Supplier<T> action) {
    long started = System.nanoTime();
    try {
      return action.get();
    } catch (RuntimeException | Error failure) {
      var context = CURRENT.get();
      if (context != null && !context.matches(failure)) {
        context.stageFailure = failure;
        context.failureStage = stage;
        context.failureStageDurationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
      }
      throw failure;
    }
  }

  public String failureStage(Throwable failure) {
    return matches(failure) ? failureStage : null;
  }

  public Long failureStageDurationMs(Throwable failure) {
    return matches(failure) ? failureStageDurationMs : null;
  }

  private boolean matches(Throwable failure) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (Throwable current = failure; current != null && seen.add(current); current = current.getCause()) {
      if (current == stageFailure) return true;
    }
    return false;
  }

  @Override
  public void close() {
    if (previous == null) CURRENT.remove();
    else CURRENT.set(previous);
  }
}
