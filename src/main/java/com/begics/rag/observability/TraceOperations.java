package com.begics.rag.observability;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

@Component
public class TraceOperations {
  private static final String TRACEPARENT_PATTERN =
      "^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$";
  private static final java.util.regex.Pattern TRACEPARENT = java.util.regex.Pattern.compile(TRACEPARENT_PATTERN);

  private final io.opentelemetry.api.trace.Tracer tracer;

  public TraceOperations(OpenTelemetry openTelemetry) {
    this.tracer = openTelemetry.getTracer("com.begics.rag");
  }

  public static TraceOperations noop() {
    return new TraceOperations(OpenTelemetry.noop());
  }

  public <T> T span(String name, Function<Span, T> operation) {
    Span span = tracer.spanBuilder(name).startSpan();
    try (Scope ignored = span.makeCurrent()) {
      return operation.apply(span);
    } catch (RuntimeException | Error exception) {
      span.setAttribute("error.type", exception.getClass().getName());
      span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR);
      throw exception;
    } finally {
      span.end();
    }
  }

  public void span(String name, Runnable operation) {
    span(name, ignored -> {
      operation.run();
      return null;
    });
  }

  public String captureTraceparent() {
    SpanContext context = Span.current().getSpanContext();
    if (!context.isValid()) {
      return null;
    }
    return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-"
        + (context.getTraceFlags().isSampled() ? "01" : "00");
  }

  public <T> T withParent(String traceparent, Supplier<T> operation) {
    Context parent = contextFrom(traceparent);
    try (Scope ignored = parent.makeCurrent()) {
      return operation.get();
    }
  }

  private static Context contextFrom(String traceparent) {
    if (traceparent == null) {
      return Context.root();
    }
    java.util.regex.Matcher matcher = TRACEPARENT.matcher(traceparent);
    if (!matcher.matches() || matcher.group(1).chars().allMatch(character -> character == '0')
        || matcher.group(2).chars().allMatch(character -> character == '0')) {
      return Context.root();
    }
    SpanContext remoteParent = SpanContext.createFromRemoteParent(
        matcher.group(1), matcher.group(2), TraceFlags.fromByte((byte) Integer.parseInt(matcher.group(3), 16)),
        TraceState.getDefault());
    return Context.root().with(Span.wrap(remoteParent));
  }
}
