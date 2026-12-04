package com.begics.rag.improvement;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KnowledgeGapDetectorTest {

  private final KnowledgeGapDetector detector = new KnowledgeGapDetector();

  @Test
  void extractsSignificantTermsAndDropsStopwords() {
    assertThat(detector.topic("What is the refund policy for invoices?"))
        .isEqualTo("refund-policy-invoices");
  }

  @Test
  void capsTopicAtFourTerms() {
    assertThat(detector.topic("How do I configure the network firewall rules for the cluster?"))
        .isEqualTo("configure-network-firewall-rules");
  }

  @Test
  void returnsUnknownForBlankQuestion() {
    assertThat(detector.topic("   ")).isEqualTo("unknown");
    assertThat(detector.topic(null)).isEqualTo("unknown");
  }

  @Test
  void returnsUnknownWhenOnlyStopwordsRemain() {
    assertThat(detector.topic("what is the")).isEqualTo("unknown");
  }
}
