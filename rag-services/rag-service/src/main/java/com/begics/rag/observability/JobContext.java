package com.begics.rag.observability;

import io.opentelemetry.context.Scope;

/**
 * Request context saved with an asynchronous job and restored while the job runs: the trace parent,
 * the budget subject and the evaluation usage run. Each part may be absent.
 */
public record JobContext(String traceparent, String budgetUser, UsageContext usage) {
  public static final JobContext NONE = new JobContext(null, null, null);

  /** Restores the budget subject and usage run; the trace parent is restored by {@link TraceOperations}. */
  public Scope open() {
    Scope budget = BudgetUserContext.open(budgetUser);
    Scope usageScope = usage == null ? Scope.noop() : usage.makeCurrent();
    return () -> {
      usageScope.close();
      budget.close();
    };
  }
}
