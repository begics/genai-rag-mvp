package com.begics.rag.improvement;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.FailureMode;
import org.junit.jupiter.api.Test;

class FailureModeClassifierTest {

  private final FailureModeClassifier classifier = new FailureModeClassifier();

  @Test
  void classifiesMissingInformationAsKnowledgeGap() {
    assertThat(classifier.classify("What is the refund policy?",
        "I don't have that information.", "The answer is missing the policy.").mode())
        .isEqualTo(FailureMode.KNOWLEDGE_GAP);
  }

  @Test
  void classifiesContradictionAsHallucination() {
    assertThat(classifier.classify("What is the price?",
        "I think it might be 100.", "That is wrong.").mode())
        .isEqualTo(FailureMode.HALLUCINATION);
  }

  @Test
  void classifiesPoorPhrasingAsPresentation() {
    assertThat(classifier.classify("What is the price?",
        "As an AI I cannot help.", "The answer is too verbose.").mode())
        .isEqualTo(FailureMode.PRESENTATION);
  }

  @Test
  void classifiesCurrentEventsAsOutOfScope() {
    assertThat(classifier.classify("What is the weather today?",
        "I don't know.", null).mode())
        .isEqualTo(FailureMode.OUT_OF_SCOPE);
  }

  @Test
  void defaultsToUnclassifiedWhenNoSignal() {
    assertThat(classifier.classify("What is the price?", "The price is 17.", null).mode())
        .isEqualTo(FailureMode.UNCLASSIFIED);
  }

  @Test
  void toleratesNullInputs() {
    assertThat(classifier.classify(null, null, null).mode())
        .isEqualTo(FailureMode.UNCLASSIFIED);
  }
}
