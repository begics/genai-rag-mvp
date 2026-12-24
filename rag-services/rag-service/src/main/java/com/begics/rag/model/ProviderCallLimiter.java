package com.begics.rag.model;

import com.begics.rag.failure.CapacityExceededException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

public final class ProviderCallLimiter {
  private final MeterRegistry meters;
  private final int maxConcurrentCalls;
  private final Semaphore permits;

  public ProviderCallLimiter(MeterRegistry meters, int maxConcurrentCalls) {
    if (meters == null || maxConcurrentCalls < 1) {
      throw new IllegalArgumentException("Provider call limiter requires a meter registry and positive limit");
    }
    this.meters = meters;
    this.maxConcurrentCalls = maxConcurrentCalls;
    this.permits = new Semaphore(maxConcurrentCalls);
    Gauge.builder("rag.provider.active", this, ProviderCallLimiter::activeCalls)
        .register(meters);
    Gauge.builder("rag.provider.limit", this, limiter -> limiter.maxConcurrentCalls)
        .register(meters);
  }

  public <T> T call(Operation operation, Supplier<T> action) {
    String operationName = operation.name().toLowerCase(Locale.ROOT);
    if (!permits.tryAcquire()) {
      Counter.builder("rag.provider.rejected")
          .tag("operation", operationName)
          .register(meters)
          .increment();
      throw new CapacityExceededException(
          "The AI service is busy. Wait a moment, then try your question or operation again.");
    }

    Timer timer = Timer.builder("rag.provider.calls")
        .tag("operation", operationName)
        .register(meters);
    try {
      return timer.record(action);
    } catch (RuntimeException | Error exception) {
      Counter.builder("rag.provider.errors")
          .tag("operation", operationName)
          .register(meters)
          .increment();
      if (rateLimited(exception)) {
        // The provider refused for now (HTTP 429): say so, as a retryable 503, instead of an internal error.
        Counter.builder("rag.provider.rate_limited")
            .tag("operation", operationName)
            .register(meters)
            .increment();
        throw new CapacityExceededException(
            "The AI model provider is busy (too many requests). Wait a minute, then try again.", exception);
      }
      if (unavailable(exception)) {
        // The provider failed or did not answer (5xx, I/O error, timeout): a retryable 503, not an internal error.
        Counter.builder("rag.provider.unavailable")
            .tag("operation", operationName)
            .register(meters)
            .increment();
        throw new CapacityExceededException(
            "The AI model provider is not reachable right now. Wait a minute, then try again.", exception);
      }
      throw exception;
    } finally {
      permits.release();
    }
  }

  private double activeCalls() {
    return maxConcurrentCalls - permits.availablePermits();
  }

  int maxConcurrentCalls() {
    return maxConcurrentCalls;
  }

  public enum Operation {
    CHAT, STRUCTURED_CHAT, EMBEDDING, RERANK,
    TRANSCRIPTION_SUBMIT, TRANSCRIPTION_POLL, TRANSCRIPTION_DOWNLOAD
  }

  /**
   * A provider outage, possibly wrapped: a 5xx answer or an I/O failure (including timeouts) from the OpenAI client or
   * Spring's RestClient. Provider 4xx answers other than 429 and our own exceptions are not outages.
   */
  static boolean unavailable(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
      if (cause instanceof com.openai.errors.OpenAIServiceException service && service.statusCode() >= 500
          || cause instanceof com.openai.errors.OpenAIIoException
          || cause instanceof org.springframework.web.client.HttpServerErrorException
          || cause instanceof org.springframework.web.client.ResourceAccessException) {
        return true;
      }
    }
    return false;
  }

  /** A provider "too many requests" answer, possibly wrapped by the client library or an executor. */
  static boolean rateLimited(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
      if (cause instanceof com.openai.errors.RateLimitException
          || cause instanceof org.springframework.web.client.HttpClientErrorException.TooManyRequests) {
        return true;
      }
    }
    return false;
  }
}
