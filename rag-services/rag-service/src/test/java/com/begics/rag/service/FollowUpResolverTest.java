package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.model.QuestionRewriter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FollowUpResolverTest {
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final List<List<QuestionRewriter.Turn>> seen = new ArrayList<>();
  private final List<ApiModels.ConversationTurn> history =
      List.of(new ApiModels.ConversationTurn("What is Helios?", "x".repeat(700)));

  private FollowUpResolver resolver(QuestionRewriter rewriter) {
    return new FollowUpResolver(rewriter, OpenTelemetry.noop(), meters);
  }

  @Test
  void aFollowUpIsRewrittenWithShortenedEarlierAnswers() {
    String standalone = resolver((question, turns) -> {
      seen.add(turns);
      return "When is the Helios launch?";
    }).resolve("And its launch?", history);
    assertThat(standalone).isEqualTo("When is the Helios launch?");
    assertThat(seen.getFirst().getFirst().answer()).hasSize(601).endsWith("…");
    assertThat(meters.counter("rag.followup.rewrites", "outcome", "rewritten").count()).isEqualTo(1.0);
  }

  @Test
  void withoutHistoryOrRewriterOrWhenTheRewriteFailsTheQuestionIsUsedAsAsked() {
    QuestionRewriter never = (question, turns) -> { throw new AssertionError("not called"); };
    assertThat(resolver(never).resolve("q", List.of())).isEqualTo("q");
    assertThat(resolver(never).resolve("q", null)).isEqualTo("q");
    assertThat(resolver(null).resolve("q", history)).isEqualTo("q");
    QuestionRewriter failing = (question, turns) -> { throw new IllegalStateException("down"); };
    assertThat(resolver(failing).resolve("And its launch?", history)).isEqualTo("And its launch?");
    assertThat(meters.counter("rag.followup.rewrites", "outcome", "failed").count()).isEqualTo(1.0);
  }
}
