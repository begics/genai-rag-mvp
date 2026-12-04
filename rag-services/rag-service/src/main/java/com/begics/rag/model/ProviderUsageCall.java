package com.begics.rag.model;

import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import io.opentelemetry.api.trace.Span;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;

final class ProviderUsageCall {
  private final Span span;
  private Long inputTokens;
  private Long outputTokens;

  private ProviderUsageCall(Span span) {
    this.span = span;
  }

  static <T> T execute(ProviderUsageRecorder recorder, TraceOperations tracing, String operation, String model,
      boolean retriesVisible, Function<ProviderUsageCall, T> action) {
    UUID id = recorder.start(operation, model, retriesVisible);
    return tracing.span("infomaniak." + operation, span -> {
      InfomaniakUsageTracing.begin(span, operation, model);
      ProviderUsageCall call = new ProviderUsageCall(span);
      T result;
      try {
        result = action.apply(call);
      } catch (RuntimeException | Error failure) {
        try {
          recorder.finish(id, false, call.inputTokens, call.outputTokens);
        } catch (RuntimeException recordingFailure) {
          failure.addSuppressed(recordingFailure);
        }
        throw failure;
      }
      recorder.finish(id, true, call.inputTokens, call.outputTokens);
      return result;
    });
  }

  void chat(Usage usage) {
    if (usage == null || usage instanceof EmptyUsage || !valid(usage.getPromptTokens())
        || !valid(usage.getCompletionTokens())) {
      return;
    }
    inputTokens = usage.getPromptTokens().longValue();
    outputTokens = usage.getCompletionTokens().longValue();
    InfomaniakUsageTracing.chat(span, usage);
  }

  void input(Integer tokens) {
    if (!valid(tokens)) {
      return;
    }
    inputTokens = tokens.longValue();
    outputTokens = 0L;
    InfomaniakUsageTracing.input(span, tokens);
  }

  private static boolean valid(Integer count) {
    return count != null && count >= 0;
  }
}
