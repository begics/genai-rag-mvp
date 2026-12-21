package com.begics.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.service.EvaluationAblation;
import org.junit.jupiter.api.Test;

class RetrievalOptionsConfigurationTest {
  private final RetrievalOptionsConfiguration configuration = new RetrievalOptionsConfiguration();

  @Test
  void ordinaryDeploymentsKeepTheConfiguredPassageSelection() {
    assertThat(configuration.retrievalOptions(1, 3, true, new EvaluationAblation(false, "")))
        .isEqualTo(new RetrievalOptions(1, 3, true));
  }

  @Test
  void theBaselineArmSelectsPassagesWithoutNeighboursCapOrWidening() {
    assertThat(configuration.retrievalOptions(1, 3, true, new EvaluationAblation(true, "A0")))
        .isEqualTo(new RetrievalOptions(0, 0, false));
    assertThat(configuration.retrievalOptions(2, 4, true, new EvaluationAblation(true, "A1")))
        .isEqualTo(new RetrievalOptions(2, 4, true));
  }
}
