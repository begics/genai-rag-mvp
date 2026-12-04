package com.begics.rag.observability;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import java.util.UUID;

public record UsageContext(UUID runId, String suite) {
  private static final ContextKey<UsageContext> KEY = ContextKey.named("rag-usage-run");

  public UsageContext {
    if (runId == null || suite == null || !suite.matches("[a-z0-9][a-z0-9-]{0,63}")) {
      throw new IllegalArgumentException("Invalid usage run context");
    }
  }

  public static UsageContext current() {
    return Context.current().get(KEY);
  }

  public Scope makeCurrent() {
    return Context.current().with(KEY, this).makeCurrent();
  }
}
