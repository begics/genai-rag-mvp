package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.model.FollowUpWriter;
import com.begics.rag.observability.BudgetUserContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class FollowUpSuggestionsTest {
  private static final List<ApiModels.SourceReference> SOURCES =
      List.of(new ApiModels.SourceReference("d", "a.pdf", 0, "x", null));
  private final FollowUpWriter writer = mock(FollowUpWriter.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private static ApiModels.ExecutionMetadata grounding(String verdict) {
    return new ApiModels.ExecutionMetadata("m", null, "g", false, null, null, verdict);
  }

  private double count(String outcome) {
    var counter = meters.find("rag.followup.suggestions").tag("outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void suggestsForASupportedAnswerWithSourcesAndKeepsTheCallersBudgetUser() {
    AtomicReference<String> budgetUser = new AtomicReference<>();
    when(writer.suggest("Q?", "A [1].")).thenAnswer(invocation -> {
      budgetUser.set(BudgetUserContext.current());
      return List.of("Next?");
    });
    var suggestions = new FollowUpSuggestions(writer, true, Duration.ofSeconds(2), meters);

    try (var ignored = BudgetUserContext.open("alice")) {
      assertThat(suggestions.suggest("Q?", "A [1].", SOURCES, grounding("SUPPORTED"))).containsExactly("Next?");
    }
    assertThat(budgetUser.get()).isEqualTo("alice");
    assertThat(count("suggested")).isEqualTo(1);
    // A repeated answer from the cache was checked when it was written.
    assertThat(suggestions.suggest("Q?", "A [1].", SOURCES, grounding("REUSED"))).containsExactly("Next?");
  }

  @Test
  void suggestsNothingWhenOffOrForAnswersThatWereNotSupportedOrCiteNothing() {
    var off = new FollowUpSuggestions(writer, false, Duration.ofSeconds(2), meters);
    var on = new FollowUpSuggestions(writer, true, Duration.ofSeconds(2), meters);

    assertThat(off.suggest("Q?", "A.", SOURCES, grounding("SUPPORTED"))).isEmpty();
    assertThat(on.suggest("Q?", "A.", SOURCES, grounding("NOT_SUPPORTED"))).isEmpty();
    assertThat(on.suggest("Q?", "A.", SOURCES, null)).isEmpty();
    assertThat(on.suggest("Q?", "A.", List.of(), grounding("SUPPORTED"))).isEmpty();
    assertThat(on.suggest("Q?", " ", SOURCES, grounding("SUPPORTED"))).isEmpty();
    assertThat(new FollowUpSuggestions((FollowUpWriter) null, true, Duration.ofSeconds(2), meters)
        .suggest("Q?", "A.", SOURCES, grounding("SUPPORTED"))).isEmpty();
    verifyNoInteractions(writer);
  }

  @Test
  void aSlowOrFailingModelGivesNoSuggestionsWithinTheBudget() {
    when(writer.suggest(any(), any())).thenAnswer(invocation -> {
      Thread.sleep(5_000);
      return List.of("late");
    });
    var suggestions = new FollowUpSuggestions(writer, true, Duration.ofMillis(200), meters);
    long started = System.nanoTime();

    assertThat(suggestions.suggest("Q?", "A.", SOURCES, grounding("SUPPORTED"))).isEmpty();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    assertThat(count("timeout")).isEqualTo(1);

    when(writer.suggest(any(), any())).thenThrow(new IllegalStateException("invalid output"));
    assertThat(suggestions.suggest("Q?", "A.", SOURCES, grounding("SUPPORTED"))).isEmpty();
    assertThat(count("failed")).isEqualTo(1);
  }
}
