package com.begics.rag.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TraceOperationsTest {
  private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
  private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
      .addSpanProcessor(SimpleSpanProcessor.create(exporter))
      .build();
  private final OpenTelemetrySdk openTelemetry = OpenTelemetrySdk.builder()
      .setTracerProvider(tracerProvider)
      .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
      .build();
  private final TraceOperations tracing = new TraceOperations(openTelemetry);

  @AfterEach
  void closeTracerProvider() {
    tracerProvider.close();
  }

  @Test
  void propagatesTraceContextAcrossPersistedAsyncWork() {
    Span request = openTelemetry.getTracer("test").spanBuilder("http.request").startSpan();
    String[] traceparent = new String[1];
    String[] enqueueSpanId = new String[1];
    try (var ignored = request.makeCurrent()) {
      tracing.span("indexing.enqueue", span -> {
        enqueueSpanId[0] = span.getSpanContext().getSpanId();
        traceparent[0] = tracing.captureTraceparent();
        return null;
      });
    } finally {
      request.end();
    }

    tracing.withParent(traceparent[0], () -> {
      tracing.span("indexing.job", span -> {
          span.setAttribute("indexing.outcome", "completed");
          return null;
      });
      return null;
    });

    var spans = exporter.getFinishedSpanItems();
    var enqueue = spans.stream().filter(span -> span.getName().equals("indexing.enqueue")).findFirst().orElseThrow();
    var job = spans.stream().filter(span -> span.getName().equals("indexing.job")).findFirst().orElseThrow();
    assertThat(job.getTraceId()).isEqualTo(enqueue.getTraceId());
    assertThat(job.getParentSpanId()).isEqualTo(enqueueSpanId[0]);
    assertThat(job.getAttributes().get(io.opentelemetry.api.common.AttributeKey.stringKey("indexing.outcome")))
        .isEqualTo("completed");
  }

  @Test
  void marksFailuresWithoutRecordingExceptionMessages() {
    assertThatThrownBy(() -> tracing.span("rag.answer", span -> {
      throw new IllegalStateException("sensitive prompt content");
    })).isInstanceOf(IllegalStateException.class);

    var span = exporter.getFinishedSpanItems().getFirst();
    assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    assertThat(span.getAttributes().get(io.opentelemetry.api.common.AttributeKey.stringKey("error.type")))
        .isEqualTo(IllegalStateException.class.getName());
    assertThat(span.getEvents()).isEmpty();
    assertThat(span.toString()).doesNotContain("sensitive prompt content");
  }
}
