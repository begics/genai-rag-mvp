package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EvaluationAblationTest {
  @Test
  void leavesConfiguredProductionDefaultsAloneUnlessExplicitlyEnabled() {
    var disabled = new EvaluationAblation(false, "");
    assertThat(disabled.hypotheticalQueriesEnabled()).isFalse();
    assertThat(disabled.correctiveEnabled(true)).isTrue();
    assertThat(disabled.groundingRetryEnabled(true)).isTrue();
  }

  @Test
  void selectsIsolatedAblationsAndPreservesTheAgentArmDefaults() {
    for (String arm : new String[] {"A0", "A1", "A2", "A3", "A4"}) {
      assertThat(new EvaluationAblation(true, arm).hypotheticalQueriesEnabled()).isEqualTo(arm.equals("A1"));
    }
    assertThat(new EvaluationAblation(true, "A0").correctiveEnabled(true)).isFalse();
    assertThat(new EvaluationAblation(true, "A1").correctiveEnabled(true)).isFalse();
    assertThat(new EvaluationAblation(true, "A2").correctiveEnabled(false)).isTrue();
    assertThat(new EvaluationAblation(true, "A3").correctiveEnabled(true)).isFalse();
    assertThat(new EvaluationAblation(true, "A4").correctiveEnabled(true)).isTrue();
    assertThat(new EvaluationAblation(true, "A0").groundingRetryEnabled(true)).isFalse();
    assertThat(new EvaluationAblation(true, "A1").groundingRetryEnabled(true)).isFalse();
    assertThat(new EvaluationAblation(true, "A2").groundingRetryEnabled(true)).isFalse();
    assertThat(new EvaluationAblation(true, "A3").groundingRetryEnabled(false)).isTrue();
    assertThat(new EvaluationAblation(true, "A4").groundingRetryEnabled(true)).isTrue();
  }

  @Test
  void refusesAnEnabledButUnselectedArm() {
    assertThatThrownBy(() -> new EvaluationAblation(true, ""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("RAG_EVALUATION_ABLATION_ARM");
  }
}