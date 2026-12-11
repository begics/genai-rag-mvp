package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class QualityEvaluationPropertiesTest {
  @Test
  void parsesAndDeduplicatesWorkspaceAllowlist() {
    UUID first = UUID.randomUUID();
    var properties = new QualityEvaluationProperties(
        true, first + ", " + first, 1, 10, 100, "shared-secret");

    assertThat(properties.allowedWorkspaceIds()).containsExactly(first);
  }

  @Test
  void rejectsAnEnabledAllowlistWithoutAnInternalSecret() {
    assertThatThrownBy(() -> new QualityEvaluationProperties(
        true, UUID.randomUUID().toString(), 1, 10, 100, " "))
        .isInstanceOf(IllegalArgumentException.class);
  }
}