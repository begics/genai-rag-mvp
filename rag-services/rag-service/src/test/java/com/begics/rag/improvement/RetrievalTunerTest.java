package com.begics.rag.improvement;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import org.junit.jupiter.api.Test;

class RetrievalTunerTest {

  private final RetrievalTuner tuner = new RetrievalTuner();

  @Test
  void knowledgeGapWidensRetrieval() {
    RetrievalConfig current = RetrievalConfig.defaults();
    RetrievalConfig proposed = tuner.propose(current, FailureMode.KNOWLEDGE_GAP);
    assertThat(proposed.maxResults()).isEqualTo(6);
    assertThat(proposed.candidateResults()).isEqualTo(30);
  }

  @Test
  void hallucinationNarrowsResults() {
    RetrievalConfig current = RetrievalConfig.defaults();
    RetrievalConfig proposed = tuner.propose(current, FailureMode.HALLUCINATION);
    assertThat(proposed.maxResults()).isEqualTo(4);
    assertThat(proposed.candidateResults()).isEqualTo(20);
  }

  @Test
  void clampsAtUpperBound() {
    RetrievalConfig current = new RetrievalConfig(20, 100);
    RetrievalConfig proposed = tuner.propose(current, FailureMode.KNOWLEDGE_GAP);
    assertThat(proposed.maxResults()).isEqualTo(20);
    assertThat(proposed.candidateResults()).isEqualTo(100);
  }

  @Test
  void clampsAtLowerBound() {
    RetrievalConfig current = new RetrievalConfig(1, 5);
    RetrievalConfig proposed = tuner.propose(current, FailureMode.HALLUCINATION);
    assertThat(proposed.maxResults()).isEqualTo(1);
    assertThat(proposed.candidateResults()).isEqualTo(5);
  }

  @Test
  void leavesConfigUnchangedForOtherModes() {
    RetrievalConfig current = RetrievalConfig.defaults();
    assertThat(tuner.propose(current, FailureMode.PRESENTATION)).isEqualTo(current);
    assertThat(tuner.propose(current, FailureMode.OUT_OF_SCOPE)).isEqualTo(current);
    assertThat(tuner.propose(current, FailureMode.UNCLASSIFIED)).isEqualTo(current);
  }
}
