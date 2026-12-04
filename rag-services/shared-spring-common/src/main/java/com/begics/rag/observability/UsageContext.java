package com.begics.rag.observability;

import io.opentelemetry.context.Scope;
import java.util.UUID;

public record UsageContext(UUID runId, String suite) {
  // Tracing scopes can replace OpenTelemetry context; async jobs restore this scope explicitly.
  private static final ThreadLocal<UsageContext> LOCAL = new ThreadLocal<>();

  public UsageContext {
    if (runId == null || suite == null || !suite.matches("[a-z0-9][a-z0-9-]{0,63}")) {
      throw new IllegalArgumentException("Invalid usage run context");
    }
  }

  public static UsageContext current() {
    return LOCAL.get();
  }

  public Scope makeCurrent() {
    UsageContext previous = LOCAL.get();
    LOCAL.set(this);
    return () -> {
      if (previous == null) {
        LOCAL.remove();
      } else {
        LOCAL.set(previous);
      }
    };
  }
}
