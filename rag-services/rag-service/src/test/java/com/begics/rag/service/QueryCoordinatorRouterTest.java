package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.retrieval.AnswerPreset;
import com.begics.rag.retrieval.DifficultyClassifier;
import com.begics.rag.retrieval.DifficultyRouter;
import com.begics.rag.retrieval.HeuristicDifficultyClassifier;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class QueryCoordinatorRouterTest {
  private static final UUID WORKSPACE = UUID.randomUUID();

  @Test
  void routesBlankAndAutoPresetsWhilePreservingExplicitSelection() {
    RagService rag = mock(RagService.class);
    AgentService agent = mock(AgentService.class);
    when(rag.answer(any())).thenReturn(new ApiModels.QueryResponse("ok", List.of()));
    when(rag.execute(any())).thenReturn(new QueryExecutionResult(
        new ApiModels.QueryResponse("ok", List.of()), QueryExecutionResult.Outcome.ANSWERED));
    when(agent.plan(any(), any())).thenReturn(new AgentService.PlanningResult(List.of("q"), "planner", 1));

    DifficultyRouter router = new DifficultyRouter(true, new HeuristicDifficultyClassifier(), null,
        DifficultyRouter.DEFAULT_MIN_CONFIDENCE, new SimpleMeterRegistry());
    QueryCoordinator coordinator = new QueryCoordinator(rag, agent, OpenTelemetry.noop(), null, router);

    ApiModels.QueryRequest simpleAuto = new ApiModels.QueryRequest(
        "What is revDSG?", null, null, null, null, List.of(), false, null, "auto");
    var routed = coordinator.answer(QueryCommand.direct(simpleAuto, WORKSPACE, AnswerProgress.NONE, false));
    // The response says which preset the question ran with, so the ablation can report routed questions.
    assertThat(routed.executionMetadata().preset()).isEqualTo("FAST");

    ApiModels.QueryRequest explicitFast = new ApiModels.QueryRequest(
        "Compare GDPR and revDSG across all chapters.", null, null, null, null, List.of(), false, null, "fast");
    coordinator.answer(QueryCommand.direct(explicitFast, WORKSPACE, AnswerProgress.NONE, false));

    ArgumentCaptor<QueryCommand> directCaptor = ArgumentCaptor.forClass(QueryCommand.class);
    verify(rag, org.mockito.Mockito.times(2)).answer(directCaptor.capture());
    assertThat(directCaptor.getAllValues().get(0).preset()).isEqualTo(AnswerPreset.FAST);
    assertThat(directCaptor.getAllValues().get(1).preset()).isEqualTo(AnswerPreset.FAST);

    ApiModels.AgentQueryRequest agentAuto = new ApiModels.AgentQueryRequest(
        "Compare GDPR and revDSG.", null, null, null, List.of(), false, null, null);
    var agentAnswer = coordinator.agentQuery(agentAuto, WORKSPACE, AnswerProgress.NONE, false);
    assertThat(agentAnswer.executionMetadata().preset()).isEqualTo("DEEP");

    ArgumentCaptor<QueryCommand> agentCaptor = ArgumentCaptor.forClass(QueryCommand.class);
    verify(rag).execute(agentCaptor.capture());
    assertThat(agentCaptor.getValue().preset()).isEqualTo(AnswerPreset.DEEP);
  }

  @Test
  void autoPlansOnlyWhenTheRouterChoosesDeepAndARequestWithoutAPresetStillPlans() {
    RagService rag = mock(RagService.class);
    AgentService agent = mock(AgentService.class);
    when(rag.execute(any())).thenReturn(new QueryExecutionResult(
        new ApiModels.QueryResponse("ok", List.of()), QueryExecutionResult.Outcome.ANSWERED));
    when(agent.plan(any(), any())).thenReturn(new AgentService.PlanningResult(List.of("a", "b"), "planner", 1));
    QueryCoordinator coordinator = new QueryCoordinator(rag, agent, OpenTelemetry.noop(), null, new DifficultyRouter(
        true, new HeuristicDifficultyClassifier(), null, DifficultyRouter.DEFAULT_MIN_CONFIDENCE,
        new SimpleMeterRegistry()));

    var simple = coordinator.agentQuery(agentRequest("What is revDSG?", "auto"), WORKSPACE, AnswerProgress.NONE, false);

    verify(agent, org.mockito.Mockito.never()).plan(any(), any());
    assertThat(simple.executionMetadata().preset()).isEqualTo("FAST");
    assertThat(simple.executionMetadata().plannerModelId()).isNull();
    assertThat(simple.steps().getFirst().tool()).isEqualTo("router");
    assertThat(simple.steps().getFirst().detail()).isEqualTo("Chose Fast: one focused search, without planning.");
    ArgumentCaptor<QueryCommand> command = ArgumentCaptor.forClass(QueryCommand.class);
    verify(rag).execute(command.capture());
    assertThat(command.getValue().searchQueries()).containsExactly("What is revDSG?");

    var complex = coordinator.agentQuery(agentRequest("Compare GDPR and revDSG.", "auto"), WORKSPACE,
        AnswerProgress.NONE, false);
    assertThat(complex.executionMetadata().preset()).isEqualTo("DEEP");
    assertThat(complex.steps().getFirst().tool()).isEqualTo("planner");
    coordinator.agentQuery(agentRequest("What is revDSG?", null), WORKSPACE, AnswerProgress.NONE, false);
    verify(agent, org.mockito.Mockito.times(2)).plan(any(), any());
  }

  private static ApiModels.AgentQueryRequest agentRequest(String question, String preset) {
    return new ApiModels.AgentQueryRequest(question, null, null, null, List.of(), false, null, preset);
  }

  @Test
  void disabledRouterKeepsBlankAndAutoOnBalanced() {
    RagService rag = mock(RagService.class);
    AgentService agent = mock(AgentService.class);
    when(rag.answer(any())).thenReturn(new ApiModels.QueryResponse("ok", List.of()));

    QueryCoordinator coordinator = new QueryCoordinator(rag, agent, OpenTelemetry.noop());
    ApiModels.QueryRequest autoRequest = new ApiModels.QueryRequest(
        "Compare GDPR and revDSG.", null, null, null, null, List.of(), false, null, "auto");
    coordinator.answer(QueryCommand.direct(autoRequest, WORKSPACE, AnswerProgress.NONE, false));

    ArgumentCaptor<QueryCommand> captor = ArgumentCaptor.forClass(QueryCommand.class);
    verify(rag).answer(captor.capture());
    assertThat(captor.getValue().preset()).isEqualTo(AnswerPreset.BALANCED);
    assertThat(captor.getValue().presetExplicit()).isTrue();
  }
}
