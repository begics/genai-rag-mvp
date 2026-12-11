package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class QualitySamplingPolicyTest {
  private final QualitySamplingPolicy policy = new QualitySamplingPolicy();

  @Test
  void samplingIsDeterministicAndHonorsBoundaryPercentages() {
    UUID diagnosticId = UUID.fromString("f23d4b8a-2b12-4ca0-8d56-3a4b7f2c4501");

    assertThat(policy.shouldSample(diagnosticId, 0)).isFalse();
    assertThat(policy.shouldSample(diagnosticId, 100)).isTrue();
    boolean selected = policy.shouldSample(diagnosticId, 25);
    assertThat(policy.shouldSample(diagnosticId, 25)).isEqualTo(selected);
  }
}