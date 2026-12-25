package com.begics.rag.preparation.scholarly;

import java.time.Duration;

/** Fetchers that may reach a local test server: plain HTTP and loopback are allowed only in tests. */
final class LoopbackFetcher {
  private LoopbackFetcher() {}

  static SafeHttpFetcher create(Duration readTimeout, Duration totalTimeout) {
    return new SafeHttpFetcher(address -> address.isLoopbackAddress(), false, Duration.ofSeconds(2), readTimeout,
        totalTimeout, "test-agent");
  }

  static SafeHttpFetcher create() {
    return create(Duration.ofSeconds(5), Duration.ofSeconds(10));
  }
}
