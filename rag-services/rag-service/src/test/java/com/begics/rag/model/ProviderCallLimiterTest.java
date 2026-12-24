package com.begics.rag.model;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ProviderCallLimiterTest {
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final ProviderCallLimiter limiter = new ProviderCallLimiter(meters, 1);

  @Test
  void rejectsConcurrentCallsAndRecordsTheRejection() {
    String result = limiter.call(ProviderCallLimiter.Operation.CHAT, () -> {
      assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.EMBEDDING, () -> "unreachable"))
          .isInstanceOf(ResponseStatusException.class)
          .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
          .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
      return "answer";
    });

    assertThat(result).isEqualTo("answer");
    assertThat(meters.counter("rag.provider.rejected", "operation", "embedding").count()).isEqualTo(1);
    assertThat(meters.timer("rag.provider.calls", "operation", "chat").count()).isEqualTo(1);
    assertThat(meters.get("rag.provider.active").gauge().value()).isZero();
  }

  @Test
  void aProviderRateLimitBecomesARetryableBusyAnswerEvenWhenWrapped() {
    var rateLimit = com.openai.errors.RateLimitException.builder()
        .headers(com.openai.core.http.Headers.builder().build()).build();
    for (RuntimeException failure : List.of(rateLimit, new java.util.concurrent.CompletionException(rateLimit),
        org.springframework.web.client.HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests",
            org.springframework.http.HttpHeaders.EMPTY, new byte[0], null))) {
      assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.CHAT, () -> { throw failure; }))
          .isInstanceOf(com.begics.rag.failure.CapacityExceededException.class)
          .hasMessageContaining("provider is busy")
          .hasCause(failure);
    }
    assertThat(meters.counter("rag.provider.rate_limited", "operation", "chat").count()).isEqualTo(3);
    assertThat(meters.get("rag.provider.active").gauge().value()).isZero();
    IllegalStateException other = new IllegalStateException("provider failed");
    assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.CHAT, () -> { throw other; })).isSameAs(other);
  }

  /**
   * A provider outage (5xx answer, I/O error, timeout) used to escape as an internal error (HTTP 500): on 2026-12-23 a
   * failed rerank call ended two paid evaluation runs that way. It is now a retryable 503, like a rate limit.
   */
  @Test
  void aProviderOutageBecomesARetryableUnavailableAnswer() {
    var sdkServerError = com.openai.errors.InternalServerException.builder().statusCode(503)
        .headers(com.openai.core.http.Headers.builder().build()).build();
    var sdkIo = new com.openai.errors.OpenAIIoException("Request failed", new java.net.SocketTimeoutException());
    List<RuntimeException> outages = List.of(
        org.springframework.web.client.HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE,
            "Service Unavailable", org.springframework.http.HttpHeaders.EMPTY, new byte[0], null),
        org.springframework.web.client.HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "Bad Gateway",
            org.springframework.http.HttpHeaders.EMPTY, new byte[0], null),
        new org.springframework.web.client.ResourceAccessException("I/O error on POST",
            new java.net.SocketTimeoutException("Read timed out")),
        sdkServerError, sdkIo, new java.util.concurrent.CompletionException(sdkServerError));
    for (RuntimeException outage : outages) {
      assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.RERANK, () -> { throw outage; }))
          .isInstanceOf(com.begics.rag.failure.CapacityExceededException.class)
          .hasMessageContaining("provider is not reachable")
          .hasCause(outage);
    }
    assertThat(meters.counter("rag.provider.unavailable", "operation", "rerank").count()).isEqualTo(outages.size());
    assertThat(meters.get("rag.provider.active").gauge().value()).isZero();

    // Our own faults and the provider refusing the request itself stay errors, so they are not retried blindly.
    var badRequest = org.springframework.web.client.HttpClientErrorException.create(HttpStatus.BAD_REQUEST,
        "Bad Request", org.springframework.http.HttpHeaders.EMPTY, new byte[0], null);
    assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.RERANK, () -> { throw badRequest; }))
        .isSameAs(badRequest);
    IllegalStateException invalidAnswer = new IllegalStateException("invalid reranking result index");
    assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.RERANK, () -> { throw invalidAnswer; }))
        .isSameAs(invalidAnswer);
  }

  @Test
  void recordsProviderFailuresAndReleasesCapacity() {
    IllegalStateException failure = new IllegalStateException("provider failed");

    assertThatThrownBy(() -> limiter.call(ProviderCallLimiter.Operation.RERANK, () -> {
      throw failure;
    })).isSameAs(failure);

    assertThat(meters.counter("rag.provider.errors", "operation", "rerank").count()).isEqualTo(1);
    assertThat(limiter.call(ProviderCallLimiter.Operation.CHAT, () -> "capacity released"))
        .isEqualTo("capacity released");
  }
}
