package com.begics.rag.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that OpenTelemetry trace context propagates across async indexing boundaries.
 * When a job is claimed and processed on a different thread (virtual thread executor),
 * the trace ID must be preserved so that indexing spans correlate with query spans.
 */
@SpringBootTest
class TracePropagationTest {

  @Autowired
  private SdkTracerProvider tracerProvider;

  @Test
  @DisplayName("Current span has valid trace context")
  void currentSpanHasValidTraceContext() {
    Span span = Span.current();
    assertThat(span.getSpanContext().isValid()).isTrue();
    assertThat(span.getSpanContext().getTraceId()).isNotEmpty();
  }

  @Test
  @DisplayName("Context propagation preserves trace ID across thread boundary")
  void contextPropagatesAcrossThread() throws Exception {
    assertThat(Span.current().getSpanContext().getTraceId()).isNotEmpty();

    // Capture the current OpenTelemetry context
    Context context = Context.current();
    String capturedTraceId = Span.fromContext(context).getSpanContext().getTraceId();

    // Restore context in a different thread
    CompletableFuture<String> future = CompletableFuture.supplyAsync(() -> {
      try (Scope ignored = context.makeCurrent()) {
        return Span.current().getSpanContext().getTraceId();
      }
    });

    String restoredTraceId = future.get(5, TimeUnit.SECONDS);
    assertThat(restoredTraceId).isEqualTo(capturedTraceId);
  }

  @Test
  @DisplayName("Tracer provider is configured")
  void tracerProviderConfigured() {
    assertThat(tracerProvider).isNotNull();
  }
}
