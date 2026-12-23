package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EvaluationAblationTest {
  @Test
  void leavesConfiguredProductionDefaultsAloneUnlessExplicitlyEnabled() {
    var disabled = new EvaluationAblation(false, "A0");
    assertThat(disabled.activeArm()).isEmpty();
    assertThat(disabled.hypotheticalQueriesEnabled()).isFalse();
    assertThat(disabled.correctiveEnabled(true)).isTrue();
    assertThat(disabled.groundingRetryEnabled(true)).isTrue();
    assertThat(disabled.neighbours(1)).isEqualTo(1);
    assertThat(disabled.maxPerDocument(3)).isEqualTo(3);
    assertThat(disabled.broadQuestions(true)).isTrue();
    assertThat(disabled.quoteFirstRetry()).isFalse();
  }

  @Test
  void theMainArmsAddOneStageAtATime() {
    // arm: neighbours, maxPerDocument, broad, corrective, retry
    record Expected(String arm, int neighbours, int perDocument, boolean broad, boolean corrective, boolean retry) {}
    for (Expected e : new Expected[] {
        new Expected("A0", 0, 0, false, false, false),
        new Expected("A1", 1, 3, true, false, false),
        new Expected("A2", 1, 3, true, true, false),
        new Expected("A3", 1, 3, true, true, true)}) {
      var arm = new EvaluationAblation(true, e.arm());
      assertThat(arm.neighbours(1)).as(e.arm()).isEqualTo(e.neighbours());
      assertThat(arm.maxPerDocument(3)).as(e.arm()).isEqualTo(e.perDocument());
      assertThat(arm.broadQuestions(true)).as(e.arm()).isEqualTo(e.broad());
      // The arm decides, whatever the deployment configured.
      assertThat(arm.correctiveEnabled(!e.corrective())).as(e.arm()).isEqualTo(e.corrective());
      assertThat(arm.groundingRetryEnabled(!e.retry())).as(e.arm()).isEqualTo(e.retry());
      assertThat(arm.hypotheticalQueriesEnabled()).as(e.arm()).isFalse();
      assertThat(arm.quoteFirstRetry()).as(e.arm()).isFalse();
    }
  }

  @Test
  void theAgentArmKeepsTheConfiguredDefaults() {
    var agent = new EvaluationAblation(true, "a4");
    assertThat(agent.activeArm()).isEqualTo("A4");
    assertThat(agent.correctiveEnabled(true)).isTrue();
    assertThat(agent.correctiveEnabled(false)).isFalse();
    assertThat(agent.groundingRetryEnabled(false)).isFalse();
    assertThat(agent.neighbours(2)).isEqualTo(2);
  }

  @Test
  void theSideArmsChangeOneThingAgainstA3() {
    var hyde = new EvaluationAblation(true, "H");
    assertThat(hyde.hypotheticalQueriesEnabled()).isTrue();
    assertThat(hyde.correctiveEnabled(false)).isTrue();
    assertThat(hyde.groundingRetryEnabled(false)).isTrue();
    assertThat(hyde.quoteFirstRetry()).isFalse();
    var quote = new EvaluationAblation(true, "R");
    assertThat(quote.quoteFirstRetry()).isTrue();
    assertThat(quote.hypotheticalQueriesEnabled()).isFalse();
    assertThat(quote.groundingRetryEnabled(false)).isTrue();
    assertThat(quote.neighbours(1)).isEqualTo(1);
    assertThat(quote.difficultyRouting(true)).isFalse();
    var routed = new EvaluationAblation(true, "D");
    assertThat(routed.difficultyRouting(false)).isTrue();
    assertThat(routed.correctiveEnabled(false)).isTrue();
    assertThat(routed.groundingRetryEnabled(false)).isTrue();
    assertThat(routed.quoteFirstRetry()).isFalse();
    assertThat(routed.hypotheticalQueriesEnabled()).isFalse();
  }

  @Test
  void onlyArmDRoutesWhileAnAblationRunsAndTheSettingDecidesOtherwise() {
    assertThat(new EvaluationAblation(true, "A3").difficultyRouting(true)).isFalse();
    assertThat(new EvaluationAblation(false, "").difficultyRouting(true)).isTrue();
    assertThat(new EvaluationAblation(false, "").difficultyRouting(false)).isFalse();
  }

  @Test
  void refusesAnEnabledButUnknownOrUnselectedArm() {
    for (String arm : new String[] {"", "A5", "hyde"}) {
      assertThatThrownBy(() -> new EvaluationAblation(true, arm))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("RAG_EVALUATION_ABLATION_ARM");
    }
  }
}
