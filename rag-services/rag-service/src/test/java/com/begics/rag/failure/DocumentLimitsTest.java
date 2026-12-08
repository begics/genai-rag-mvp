package com.begics.rag.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class DocumentLimitsTest {
  @Test
  void readsEnvironmentOverrides() {
    new ApplicationContextRunner()
        .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
            new SystemEnvironmentPropertySource("demo-test", Map.of(
                "RAG_LIMITS_FILE_BYTES", "10",
                "RAG_LIMITS_BATCH_FILES", "2",
                "RAG_LIMITS_BATCH_BYTES", "20",
                "RAG_LIMITS_STORAGE_BYTES", "100",
                "RAG_LIMITS_INDEX_BYTES", "200",
                "RAG_LIMITS_EXTRACTED_CHARACTERS", "5"))))
        .withUserConfiguration(DocumentLimits.class)
        .run(context -> assertThat(context.getBean(DocumentLimits.class))
            .isEqualTo(new DocumentLimits(10, 2, 20, 100, 200, 5)));
  }

  @Test
  void rejectsUnsupportedOrInconsistentValues() {
    assertThatThrownBy(() -> new DocumentLimits(52_428_801, 2, 52_428_801, 100, 100, 5))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DocumentLimits(10, 2, 9, 100, 100, 5))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DocumentLimits(10, 2, 20, 100, 100, 2_500_001))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
