package com.begics.rag.improvement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.store.ImprovementStore;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SelfImprovementServiceTest {

  private final ImprovementStore store = Mockito.mock(ImprovementStore.class);
  private final FailureModeClassifier classifier = Mockito.mock(FailureModeClassifier.class);
  private final KnowledgeGapDetector gapDetector = Mockito.mock(KnowledgeGapDetector.class);
  private final RetrievalTuner tuner = Mockito.mock(RetrievalTuner.class);
  private final SelfImprovementService service =
      new SelfImprovementService(store, classifier, gapDetector, tuner);
  private final UUID workspaceId = UUID.randomUUID();

  @Test
  void clampsTheLimitOfKnowledgeGapsAndEventsToOneToOneHundred() {
    service.knowledgeGaps(workspaceId, -5);
    service.knowledgeGaps(workspaceId, 1_000_000);
    service.knowledgeGaps(workspaceId, 20);
    verify(store).topKnowledgeGaps(workspaceId, 1);
    verify(store).topKnowledgeGaps(workspaceId, 100);
    verify(store).topKnowledgeGaps(workspaceId, 20);
    service.events(workspaceId, 0);
    service.events(workspaceId, 101);
    service.events(workspaceId, 50);
    verify(store).improvementEvents(workspaceId, 1);
    verify(store).improvementEvents(workspaceId, 100);
    verify(store).improvementEvents(workspaceId, 50);
  }

  @Test
  void classifiesFeedbackAndRecordsKnowledgeGaps() {
    ImprovementStore.UnhelpfulFeedback gap =
        new ImprovementStore.UnhelpfulFeedback(1L, "What is the refund policy?", "I don't know.", "missing");
    when(store.unclassifiedFeedback(workspaceId, 50)).thenReturn(List.of(gap));
    when(classifier.classify(gap.question(), gap.answer(), gap.comment()))
        .thenReturn(new FailureModeClassifier.Classification(FailureMode.KNOWLEDGE_GAP, 0.9));
    when(gapDetector.topic(gap.question())).thenReturn("refund-policy");

    ApiModels.SelfImprovementCycleResponse response = service.runCycle(workspaceId);

    assertThat(response.classified()).isEqualTo(1);
    assertThat(response.gapsRecorded()).isEqualTo(1);
    assertThat(response.failureModes()).containsEntry("KNOWLEDGE_GAP", 1);
    verify(store).saveClassification(1L, workspaceId, FailureMode.KNOWLEDGE_GAP, 0.9);
    verify(store).recordKnowledgeGap(workspaceId, "refund-policy", gap.question());
  }

  @Test
  void recordsARecommendationWithoutApplyingItWhenEnoughKnowledgeGapsExist() {
    ImprovementStore.UnhelpfulFeedback gap =
        new ImprovementStore.UnhelpfulFeedback(1L, "q", "a", "missing");
    when(store.unclassifiedFeedback(workspaceId, 50))
        .thenReturn(List.of(gap, gap, gap));
    when(classifier.classify(anyString(), anyString(), anyString()))
        .thenReturn(new FailureModeClassifier.Classification(FailureMode.KNOWLEDGE_GAP, 0.9));
    when(gapDetector.topic(anyString())).thenReturn("topic");
    RetrievalConfig current = RetrievalConfig.defaults();
    RetrievalConfig proposed = new RetrievalConfig(6, 30);
    when(store.retrievalConfigForUpdate(workspaceId)).thenReturn(current);
    when(tuner.propose(current, FailureMode.KNOWLEDGE_GAP)).thenReturn(proposed);

    ApiModels.SelfImprovementCycleResponse response = service.runCycle(workspaceId);

    assertThat(response.retrievalRecommendationId()).isNotNull();
    verify(store).saveRetrievalRecommendation(workspaceId, response.retrievalRecommendationId(), current, proposed);
    verify(store, never()).saveRetrievalConfig(eq(workspaceId), any());
    verify(store).recordEvent(eq(workspaceId), eq("RETRIEVAL_RECOMMENDED"), anyString());
  }

  @Test
  void doesNotTuneRetrievalBelowThreshold() {
    ImprovementStore.UnhelpfulFeedback gap =
        new ImprovementStore.UnhelpfulFeedback(1L, "q", "a", "missing");
    when(store.unclassifiedFeedback(workspaceId, 50)).thenReturn(List.of(gap));
    when(classifier.classify(anyString(), anyString(), anyString()))
        .thenReturn(new FailureModeClassifier.Classification(FailureMode.KNOWLEDGE_GAP, 0.9));
    when(gapDetector.topic(anyString())).thenReturn("topic");

    ApiModels.SelfImprovementCycleResponse response = service.runCycle(workspaceId);

    assertThat(response.retrievalRecommendationId()).isNull();
    verify(store, never()).saveRetrievalConfig(eq(workspaceId), any());
  }

  @Test
  void returnsEmptyCycleWhenNoUnclassifiedFeedback() {
    when(store.unclassifiedFeedback(workspaceId, 50)).thenReturn(List.of());
    ApiModels.SelfImprovementCycleResponse response = service.runCycle(workspaceId);
    assertThat(response.classified()).isZero();
    assertThat(response.retrievalRecommendationId()).isNull();
  }

  @Test
  void updatesRetrievalConfigExplicitly() {
    ApiModels.RetrievalConfigRequest request = new ApiModels.RetrievalConfigRequest(7, 40);
    when(store.retrievalConfigForUpdate(workspaceId)).thenReturn(RetrievalConfig.defaults());
    ApiModels.RetrievalConfigResponse response = service.updateRetrievalConfig(workspaceId, request);
    assertThat(response.maxResults()).isEqualTo(7);
    assertThat(response.candidateResults()).isEqualTo(40);
    verify(store).saveRetrievalConfig(workspaceId, new RetrievalConfig(7, 40));
    verify(store).recordEvent(workspaceId, "RETRIEVAL_CONFIG_SET",
        "{\"maxResults\":7,\"candidateResults\":40,\"atomic\":true,\"from\":{\"maxResults\":5,\"candidateResults\":20},"
            + "\"to\":{\"maxResults\":7,\"candidateResults\":40}}");
  }

  @Test
  void authorizedApplyUpdatesSettingsAndAuditsDecision() {
    UUID recommendationId = UUID.randomUUID();
    RetrievalConfig current = RetrievalConfig.defaults();
    RetrievalConfig proposed = new RetrievalConfig(6, 30);
    var pending = new ImprovementStore.RetrievalRecommendation(
        recommendationId, current, proposed, "PENDING", Instant.EPOCH, null, null);
    var applied = new ImprovementStore.RetrievalRecommendation(
        recommendationId, current, proposed, "APPLIED", Instant.EPOCH, Instant.now(), "reviewer");
    when(store.retrievalRecommendationForUpdate(workspaceId, recommendationId))
        .thenReturn(Optional.of(pending), Optional.of(applied));
    when(store.retrievalConfigForUpdate(workspaceId)).thenReturn(current);

    var response = service.decideRetrievalRecommendation(workspaceId, recommendationId,
        new ApiModels.RetrievalRecommendationDecisionRequest(ApiModels.RetrievalRecommendationDecision.APPLY),
        "reviewer");

    assertThat(response.status()).isEqualTo("APPLIED");
    verify(store).lockWorkspace(workspaceId);
    verify(store).saveRetrievalConfig(workspaceId, proposed);
    verify(store).decideRetrievalRecommendation(workspaceId, recommendationId, "APPLY", "reviewer");
    verify(store).recordEvent(eq(workspaceId), eq("RETRIEVAL_CONFIG_SET"), anyString());
  }

  @Test
  void rejectLeavesActiveSettingsUntouchedAndAuditsDecision() {
    UUID recommendationId = UUID.randomUUID();
    var pending = new ImprovementStore.RetrievalRecommendation(
        recommendationId, RetrievalConfig.defaults(), new RetrievalConfig(6, 30), "PENDING", Instant.EPOCH, null, null);
    var rejected = new ImprovementStore.RetrievalRecommendation(
        recommendationId, pending.current(), pending.proposed(), "REJECTED", Instant.EPOCH, Instant.now(), "reviewer");
    when(store.retrievalRecommendationForUpdate(workspaceId, recommendationId))
        .thenReturn(Optional.of(pending), Optional.of(rejected));

    var response = service.decideRetrievalRecommendation(workspaceId, recommendationId,
        new ApiModels.RetrievalRecommendationDecisionRequest(ApiModels.RetrievalRecommendationDecision.REJECT),
        "reviewer");

    assertThat(response.status()).isEqualTo("REJECTED");
    verify(store, never()).retrievalConfigForUpdate(workspaceId);
    verify(store, never()).saveRetrievalConfig(eq(workspaceId), any());
    verify(store).decideRetrievalRecommendation(workspaceId, recommendationId, "REJECT", "reviewer");
  }

  @Test
  void refusesToApplyARecommendationWhenSettingsHaveSinceChanged() {
    UUID recommendationId = UUID.randomUUID();
    RetrievalConfig current = RetrievalConfig.defaults();
    var pending = new ImprovementStore.RetrievalRecommendation(
        recommendationId, current, new RetrievalConfig(6, 30), "PENDING", Instant.EPOCH, null, null);
    when(store.retrievalRecommendationForUpdate(workspaceId, recommendationId)).thenReturn(Optional.of(pending));
    when(store.retrievalConfigForUpdate(workspaceId)).thenReturn(new RetrievalConfig(8, 40));

    assertThatThrownBy(() -> service.decideRetrievalRecommendation(workspaceId, recommendationId,
        new ApiModels.RetrievalRecommendationDecisionRequest(ApiModels.RetrievalRecommendationDecision.APPLY),
        "reviewer"))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
        .extracting(error -> ((org.springframework.web.server.ResponseStatusException) error).getStatusCode())
        .isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
    verify(store, never()).saveRetrievalConfig(eq(workspaceId), any());
    verify(store, never()).decideRetrievalRecommendation(any(), any(), anyString(), anyString());
  }
}
