package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class QualityEvaluationServiceTest {
  @Test
  void returnsNoClaimsWhenEvaluationIsDisabled() {
    var properties = org.mockito.Mockito.mock(QualityEvaluationProperties.class);
    var store = org.mockito.Mockito.mock(QualityEvaluationStore.class);
    var service = new QualityEvaluationService(properties, store);

    assertThat(service.claimBatch()).isEmpty();
    org.mockito.Mockito.verifyNoInteractions(store);
  }

  @Test
  void claimsTheConfiguredBoundedBatch() {
    var properties = org.mockito.Mockito.mock(QualityEvaluationProperties.class);
    var store = org.mockito.Mockito.mock(QualityEvaluationStore.class);
    UUID workspace = UUID.randomUUID();
    when(properties.enabled()).thenReturn(true);
    when(properties.allowedWorkspaceIds()).thenReturn(List.of(workspace));
    when(properties.samplePercent()).thenReturn(5);
    when(properties.maxPerDay()).thenReturn(10);
    when(properties.batchSize()).thenReturn(20);
    List<QualityEvaluationService.ClaimedEvaluation> expected = List.of(
        new QualityEvaluationService.ClaimedEvaluation(UUID.randomUUID(), "{}"));
    when(store.claimBatch(List.of(workspace), 5, 10, 20)).thenReturn(expected);

    assertThat(new QualityEvaluationService(properties, store).claimBatch()).isEqualTo(expected);
  }

  @Test
  void validatesScoresTokensAndModelBeforeCompletion() {
    var store = org.mockito.Mockito.mock(QualityEvaluationStore.class);
    var service = new QualityEvaluationService(
        org.mockito.Mockito.mock(QualityEvaluationProperties.class), store);
    UUID id = UUID.randomUUID();
    var valid = new QualityEvaluationService.EvaluationResult(
        4, 3, 2, "NONE", 10, 2, "judge-model");

    service.complete(id, valid);
    verify(store).complete(id, valid);

    for (var invalid : List.of(
        new QualityEvaluationService.EvaluationResult(-1, 0, 0, "NONE", 0, 0, "m"),
        new QualityEvaluationService.EvaluationResult(0, 5, 0, "NONE", 0, 0, "m"),
        new QualityEvaluationService.EvaluationResult(0, 0, 5, "NONE", 0, 0, "m"),
        new QualityEvaluationService.EvaluationResult(0, 0, 0, "UNKNOWN", 0, 0, "m"),
        new QualityEvaluationService.EvaluationResult(0, 0, 0, "NONE", -1, 0, "m"),
        new QualityEvaluationService.EvaluationResult(0, 0, 0, "NONE", 0, -1, "m"),
        new QualityEvaluationService.EvaluationResult(0, 0, 0, "NONE", 0, 0, " "),
        new QualityEvaluationService.EvaluationResult(0, 0, 0, "NONE", 0, 0,
            "m".repeat(161)))) {
      assertThatThrownBy(() -> service.complete(id, invalid))
          .isInstanceOfSatisfying(ResponseStatusException.class,
              error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
  }

  @Test
  void recordsFailure() {
    var store = org.mockito.Mockito.mock(QualityEvaluationStore.class);
    UUID id = UUID.randomUUID();

    new QualityEvaluationService(
        org.mockito.Mockito.mock(QualityEvaluationProperties.class), store).fail(id);

    verify(store).fail(id);
  }
}
