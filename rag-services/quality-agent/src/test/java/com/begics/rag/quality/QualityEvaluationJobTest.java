package com.begics.rag.quality;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QualityEvaluationJobTest {
  @Test
  void doesNothingWhenEvaluationIsDisabled() {
    var properties = mock(QualityAgentProperties.class);
    var client = mock(QualityEvaluationClient.class);
    var judge = mock(InfomaniakQualityJudge.class);
    when(properties.enabled()).thenReturn(false);

    new QualityEvaluationJob(properties, client, judge).evaluateSamples();

    verifyNoInteractions(client, judge);
  }

  @Test
  void completesSuccessfulAssessments() {
    var properties = enabledProperties();
    var client = mock(QualityEvaluationClient.class);
    var judge = mock(InfomaniakQualityJudge.class);
    var item = new QualityEvaluationClient.WorkItem(UUID.randomUUID(), "{}");
    var assessment = new QualityAssessment(4, 4, 4, "NONE", 10, 2);
    when(client.claimBatch()).thenReturn(List.of(item));
    when(judge.evaluate("{}")).thenReturn(assessment);

    new QualityEvaluationJob(properties, client, judge).evaluateSamples();

    verify(client).complete(item, assessment);
  }

  @Test
  void keepsPollingAfterClaimOrAssessmentFailure() {
    var properties = enabledProperties();
    var client = mock(QualityEvaluationClient.class);
    var judge = mock(InfomaniakQualityJudge.class);
    var first = new QualityEvaluationClient.WorkItem(UUID.randomUUID(), "first");
    var second = new QualityEvaluationClient.WorkItem(UUID.randomUUID(), "second");
    when(client.claimBatch()).thenReturn(List.of(first, second));
    when(judge.evaluate("first")).thenThrow(new IllegalStateException("provider"));
    doThrow(new IllegalStateException("internal")).when(client).fail(first);
    when(judge.evaluate("second")).thenReturn(new QualityAssessment(3, 3, 3, "NONE", 1, 1));

    new QualityEvaluationJob(properties, client, judge).evaluateSamples();

    verify(client).fail(first);
    verify(client).complete(second, new QualityAssessment(3, 3, 3, "NONE", 1, 1));
  }

  @Test
  void stopsTheCurrentCycleWhenClaimingFails() {
    var properties = enabledProperties();
    var client = mock(QualityEvaluationClient.class);
    var judge = mock(InfomaniakQualityJudge.class);
    when(client.claimBatch()).thenThrow(new IllegalStateException("offline"));

    new QualityEvaluationJob(properties, client, judge).evaluateSamples();

    verifyNoInteractions(judge);
  }

  private static QualityAgentProperties enabledProperties() {
    var properties = mock(QualityAgentProperties.class);
    when(properties.enabled()).thenReturn(true);
    return properties;
  }
}
