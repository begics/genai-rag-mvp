package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.model.AgentPlanner;
import com.begics.rag.store.DocumentStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class AgentServiceTest {
  private static final UUID WORKSPACE_ID = UUID.randomUUID();
  private final AgentPlanner planner = Mockito.mock(AgentPlanner.class);
  private final DocumentStore documents = Mockito.mock(DocumentStore.class);
  private final AgentService service = new AgentService(planner, documents);

  @Test
  void buildsAValidatedPlanFromIndexedWorkspaceDocuments() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of(
        new DocumentStore.IndexedDocument("empty", "empty.txt", 0, 10),
        new DocumentStore.IndexedDocument("manual", "uploads/manual.PDF", 2, 100)));
    when(planner.modelId()).thenReturn("planner-model");
    when(planner.plan(eq("How does setup work?"), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of(" setup ", "setup", "prerequisites")));

    AgentService.PlanningResult result = service.plan("How does setup work?", WORKSPACE_ID);

    assertThat(result.searchQueries()).containsExactly("setup", "prerequisites");
    assertThat(result.plannerModelId()).isEqualTo("planner-model");
    assertThat(result.documentCount()).isEqualTo(1);
    ArgumentCaptor<List<AgentPlanner.AgentDocument>> documentsCaptor = ArgumentCaptor.forClass(List.class);
    verify(planner).plan(eq("How does setup work?"), documentsCaptor.capture());
    assertThat(documentsCaptor.getValue()).containsExactly(
        new AgentPlanner.AgentDocument("manual", "manual.PDF", "pdf"));
    verify(documents).listIndexedDocumentsForPlanning(WORKSPACE_ID, 100);
  }

  @Test
  void recordsThePlannerCallAsAQueryStageWhetherItSucceedsOrFails() {
    var meters = new SimpleMeterRegistry();
    var metered = new AgentService(planner, documents, OpenTelemetry.noop(), meters);
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    when(planner.plan(any(), any()))
        .thenReturn(new AgentPlanner.AgentPlan(List.of("setup")))
        .thenThrow(new AgentPlanner.PlannerUnavailableException("down", new RuntimeException()));

    metered.plan("question", WORKSPACE_ID);
    assertThatThrownBy(() -> metered.plan("question", WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class);

    assertThat(meters.get("rag.query.stage.duration").tag("stage", "plan").timer().count())
        .isEqualTo(2);
  }

  @Test
  void rejectsPlansWithTooManySearchQueries() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    when(planner.plan(any(), any())).thenReturn(
        new AgentPlanner.AgentPlan(List.of("one", "two", "three", "four")));

    assertThatThrownBy(() -> service.plan("question", WORKSPACE_ID))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("invalid search plan");
  }

  @Test
  void rejectsPlaceholderAndOversizedSearchQueries() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    for (String query : List.of("null", "none", "n/a", "/", "x".repeat(501))) {
      when(planner.plan(any(), any())).thenReturn(new AgentPlanner.AgentPlan(List.of(query)));
      assertThatThrownBy(() -> service.plan("question", WORKSPACE_ID))
          .isInstanceOf(ResponseStatusException.class)
          .hasMessageContaining("invalid search query");
    }
  }

  @Test
  void mapsPlannerAvailabilityFailureToServiceUnavailable() {
    when(documents.listIndexedDocumentsForPlanning(WORKSPACE_ID, 100)).thenReturn(List.of());
    when(planner.plan(any(), any())).thenThrow(
        new AgentPlanner.PlannerUnavailableException("offline", new IllegalStateException("offline")));

    assertThatThrownBy(() -> service.plan("question", WORKSPACE_ID))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
  }
}
