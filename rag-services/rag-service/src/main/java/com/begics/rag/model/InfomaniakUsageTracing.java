package com.begics.rag.model;

import io.opentelemetry.api.trace.Span;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;

final class InfomaniakUsageTracing {
  private InfomaniakUsageTracing() {}

  static void begin(Span span, String operation, String model) {
    span.setAttribute("gen_ai.operation.name", operation);
    span.setAttribute("gen_ai.provider.name", "infomaniak");
    span.setAttribute("gen_ai.request.model", model);
    span.setAttribute("rag.provider.call.scope", "logical");
    span.setAttribute("rag.provider.usage.status", "unknown");
  }

  static void chat(Span span, Usage usage) {
    if (usage == null || usage instanceof EmptyUsage
        || !valid(usage.getPromptTokens()) || !valid(usage.getCompletionTokens())) {
      return;
    }
    span.setAttribute("gen_ai.usage.input_tokens", usage.getPromptTokens().longValue());
    span.setAttribute("gen_ai.usage.output_tokens", usage.getCompletionTokens().longValue());
    span.setAttribute("rag.provider.usage.status", "reported");
  }

  static void input(Span span, Integer tokens) {
    if (!valid(tokens)) {
      return;
    }
    span.setAttribute("gen_ai.usage.input_tokens", tokens.longValue());
    span.setAttribute("rag.provider.usage.status", "reported");
  }

  private static boolean valid(Integer count) {
    return count != null && count >= 0;
  }
}
