package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NoopImprovementStoreTest {
  private final NoopImprovementStore store = new NoopImprovementStore();
  private final UUID workspace = UUID.randomUUID();

  @Test
  void readsReturnSafeDefaults() {
    assertThat(store.unclassifiedFeedback(workspace, 10)).isEmpty();
    assertThat(store.topKnowledgeGaps(workspace, 10)).isEmpty();
    assertThat(store.retrievalRecommendations(workspace, 10)).isEmpty();
    assertThat(store.retrievalRecommendationForUpdate(workspace, UUID.randomUUID())).isEmpty();
    assertThat(store.retrievalConfig(workspace)).isEqualTo(RetrievalConfig.defaults());
    assertThat(store.retrievalConfigForUpdate(workspace)).isEqualTo(RetrievalConfig.defaults());
    assertThat(store.activePrompt(workspace)).isNull();
    assertThat(store.promptVersion(workspace, "v1")).isEmpty();
    assertThat(store.promptVersions(workspace)).isEmpty();
    assertThat(store.improvementEvents(workspace, 10)).isEmpty();
    assertThat(store.classifiedFeedbackCount(workspace)).isZero();
  }

  @Test
  void writesAreDiscardedWithoutFailing() {
    var config = RetrievalConfig.defaults();
    assertThatCode(() -> {
      store.saveClassification(1L, workspace, FailureMode.values()[0], 0.9);
      store.recordKnowledgeGap(workspace, "topic", "question?");
      store.saveRetrievalRecommendation(workspace, UUID.randomUUID(), config, config);
      store.decideRetrievalRecommendation(workspace, UUID.randomUUID(), "APPROVED", "alice");
      store.saveRetrievalConfig(workspace, config);
      store.savePrompt(workspace, "v1", "instruction", "DRAFT");
      store.lockWorkspace(workspace);
      store.promotePrompt(workspace, "v1");
      store.recordEvent(workspace, "EVENT", "{}");
    }).doesNotThrowAnyException();
    assertThat(store.improvementEvents(workspace, 10)).isEmpty();
  }
}
