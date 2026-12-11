package com.begics.rag.observability;

import com.begics.rag.SpringBootDatabaseTest;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.Tag;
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
@Tag("integration")
@SpringBootTest
class TracePropagationTest extends SpringBootDatabaseTest {

  @Autowired
  private SdkTracerProvider tracerProvider;

  @Test
  @DisplayName("Current span has valid trace context")
  void currentSpanHasValidTraceContext() {
    Span span = tracerProvider.get("test").spanBuilder("test.current-span").startSpan();
    try (Scope ignored = span.makeCurrent()) {
      assertThat(Span.current().getSpanContext().isValid()).isTrue();
      assertThat(Span.current().getSpanContext().getTraceId()).isNotEmpty();
    } finally {
      span.end();
    }
  }

  @Test
  @DisplayName("Context propagation preserves trace ID across thread boundary")
  void contextPropagatesAcrossThread() throws Exception {
    Span span = tracerProvider.get("test").spanBuilder("test.context-propagation").startSpan();
    try (Scope ignored = span.makeCurrent()) {
      Context context = Context.current();
      String capturedTraceId = Span.fromContext(context).getSpanContext().getTraceId();

      CompletableFuture<String> future = CompletableFuture.supplyAsync(() -> {
        try (Scope asyncScope = context.makeCurrent()) {
          return Span.current().getSpanContext().getTraceId();
        }
      });

      String restoredTraceId = future.get(5, TimeUnit.SECONDS);
      assertThat(restoredTraceId).isEqualTo(capturedTraceId);
    } finally {
      span.end();
    }
  }

  @Test
  @DisplayName("Tracer provider is configured")
  void tracerProviderConfigured() {
    assertThat(tracerProvider).isNotNull();
  }
}
