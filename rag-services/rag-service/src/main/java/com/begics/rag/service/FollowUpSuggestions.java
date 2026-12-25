package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.model.FollowUpWriter;
import com.begics.rag.observability.BudgetUserContext;
import com.begics.rag.observability.UsageContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Suggests up to three follow-up questions for a grounded answer, when the reader asks for them. It runs within a small
 * time budget; when it is off, fails or runs out of time there are simply no suggestions.
 */
@Component
public class FollowUpSuggestions implements AutoCloseable {
  private static final Logger log = LoggerFactory.getLogger(FollowUpSuggestions.class);

  /** Checked for this answer, or for the cached answer it repeats. */
  private static final java.util.Set<String> GROUNDED = java.util.Set.of("SUPPORTED", "REUSED");

  private final FollowUpWriter writer;
  private final boolean enabled;
  private final Duration budget;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final MeterRegistry meters;

  @Autowired
  public FollowUpSuggestions(ObjectProvider<FollowUpWriter> writer,
      @Value("${rag.generation.follow-ups:true}") boolean enabled,
      @Value("${rag.generation.follow-ups-budget:4s}") Duration budget, MeterRegistry meters) {
    this(writer.getIfAvailable(), enabled, budget, meters);
  }

  FollowUpSuggestions(FollowUpWriter writer, boolean enabled, Duration budget, MeterRegistry meters) {
    this.writer = writer;
    this.enabled = enabled;
    this.budget = budget;
    this.meters = meters;
  }

  /** Suggestions for an answer whose grounding check passed and that cites sources; otherwise none. */
  public List<String> suggest(String question, String answer, List<ApiModels.SourceReference> sources,
      ApiModels.ExecutionMetadata metadata) {
    if (!enabled || writer == null || question == null || question.isBlank() || answer == null || answer.isBlank()
        || sources == null || sources.isEmpty() || metadata == null || !GROUNDED.contains(metadata.grounding())) {
      return List.of();
    }
    // The call runs on its own thread so the budget can stop it; it keeps the caller's trace, budget and run.
    Context trace = Context.current();
    String budgetUser = BudgetUserContext.current();
    UsageContext usage = UsageContext.current();
    Future<List<String>> call = executor.submit(trace.wrap(() -> {
      try (var ignoredBudget = BudgetUserContext.open(budgetUser);
           Scope ignoredUsage = usage == null ? Scope.noop() : usage.makeCurrent()) {
        return writer.suggest(question, answer);
      }
    }));
    try {
      List<String> questions = call.get(budget.toMillis(), TimeUnit.MILLISECONDS);
      count("suggested");
      return questions;
    } catch (TimeoutException exception) {
      call.cancel(true);
      count("timeout");
      return List.of();
    } catch (ExecutionException exception) {
      count("failed");
      log.warn("Follow-up suggestions failed: {}", exception.getCause().getClass().getSimpleName());
      return List.of();
    } catch (InterruptedException exception) {
      call.cancel(true);
      Thread.currentThread().interrupt();
      return List.of();
    }
  }

  private void count(String outcome) {
    Counter.builder("rag.followup.suggestions").tag("outcome", outcome)
        .description("Follow-up question suggestions after grounded answers").register(meters).increment();
  }

  @Override
  public void close() {
    executor.shutdownNow();
  }
}
