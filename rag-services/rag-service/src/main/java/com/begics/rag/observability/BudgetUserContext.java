package com.begics.rag.observability;

import io.opentelemetry.context.Scope;

public final class BudgetUserContext {
  private static final ThreadLocal<String> USER = new ThreadLocal<>();

  private BudgetUserContext() {}

  public static String current() {
    return USER.get();
  }

  public static Scope open(String user) {
    String previous = USER.get();
    if (user == null) USER.remove();
    else USER.set(user);
    return () -> {
      if (previous == null) USER.remove();
      else USER.set(previous);
    };
  }
}
