package com.begics.rag.catalog;

import java.time.Duration;

/** Keeps a minimum gap between requests to one catalog; a request waits for its turn, at most a few seconds. */
final class RequestSpacing {
  private final long intervalNanos;
  private final long maxWaitNanos;
  private long next = System.nanoTime();

  RequestSpacing(Duration interval, Duration maxWait) {
    this.intervalNanos = interval.toNanos();
    this.maxWaitNanos = maxWait.toNanos();
  }

  void await() {
    long wait;
    synchronized (this) {
      long now = System.nanoTime();
      wait = next - now;
      if (wait > maxWaitNanos) throw new CatalogHttp.CatalogUnavailableException("is busy; try again shortly");
      next = Math.max(now, next) + intervalNanos;
    }
    if (wait > 0) {
      try {
        Thread.sleep(Duration.ofNanos(wait));
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new CatalogHttp.CatalogUnavailableException("did not answer in time");
      }
    }
  }
}
