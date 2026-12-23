package com.begics.rag.preparation.scholarly;

import java.time.Duration;

/** A fetcher configured like production (public addresses, https only) for opt-in tests against real services. */
public final class LiveFetchers {
  private LiveFetchers() {
  }

  public static SafeHttpFetcher publicInternet() {
    return new SafeHttpFetcher(AddressPolicy.publicOnly(), true, Duration.ofSeconds(10), Duration.ofSeconds(60),
        Duration.ofSeconds(120), "genai-rag-mvp-live-check/1.0");
  }
}
