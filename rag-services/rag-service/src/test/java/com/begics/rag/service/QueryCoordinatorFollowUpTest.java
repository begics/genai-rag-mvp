package com.begics.rag.service;

import com.begics.rag.testsupport.RagServices;
import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.generation.GenerationRequest;
import com.begics.rag.generation.GenerationResult;
import com.begics.rag.model.AgentPlanner;
import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.RetrievalResult;
import com.begics.rag.store.DocumentStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class QueryCoordinatorFollowUpTest {
  private static final UUID WORKSPACE = UUID.fromString("00000000-0000-0000-0000-0000000000cc");
  private final List<RetrievalRequest> searches = new ArrayList<>();
  private final List<GenerationRequest> generations = new ArrayList<>();
  private final List<String> planned = new ArrayList<>();
  private final List<ApiModels.ConversationTurn> history =
      List.of(new ApiModels.ConversationTurn("What is Helios?", "A satellite programme."));

  private QueryCoordinator coordinator(boolean rewriterWorks) {
    var rag = RagServices.of(request -> {
      searches.add(request);
      return new RetrievalResult(List.of(new RetrievedChunk("00000000-0000-0000-0000-000000000001", "a.txt", 0,
          "Launch in October.", 1.0)), 1);
    }, (request, onDraft) -> {
      generations.add(request);
      return new GenerationResult(new ApiModels.QueryResponse("October [1].", List.of(),
          new ApiModels.ExecutionMetadata("m", null, "g", false, null, null, "SUPPORTED")), GenerationResult.Outcome.ANSWERED);
    }, new RequestGuardrails(""), OpenTelemetry.noop(), new SimpleMeterRegistry());
    DocumentStore documents = Mockito.mock(DocumentStore.class);
    AgentPlanner planner = (question, docs) -> {
      planned.add(question);
      return new AgentPlanner.AgentPlan(List.of("helios launch date"));
    };
    var resolver = new FollowUpResolver((question, turns) -> {
      if (!rewriterWorks) throw new IllegalStateException("down");
      return "When is the Helios launch?";
    }, OpenTelemetry.noop(), new SimpleMeterRegistry());
    return new QueryCoordinator(rag, new AgentService(planner, documents), OpenTelemetry.noop(), resolver);
  }

  @Test
  void aFollowUpIsSearchedAndAnsweredAsItsStandaloneQuestionAndSaysSo() {
    var response = coordinator(true).answer(QueryCommand.direct(
        new ApiModels.QueryRequest("And its launch?", null, null, null, null, history, true), WORKSPACE, AnswerProgress.NONE));
    assertThat(searches.getFirst().question()).isEqualTo("When is the Helios launch?");
    assertThat(searches.getFirst().searchQueries()).containsExactly("When is the Helios launch?");
    assertThat(generations.getFirst().question()).isEqualTo("When is the Helios launch?");
    assertThat(generations.getFirst().noCache()).isTrue();
    assertThat(response.executionMetadata().standaloneQuestion()).isEqualTo("When is the Helios launch?");
    assertThat(response.executionMetadata().grounding()).isEqualTo("SUPPORTED");
  }

  @Test
  void aQuestionWithoutHistoryOrAFailedRewriteKeepsItsWordingAndNoNote() {
    var plain = coordinator(true).answer(QueryCommand.direct(new ApiModels.QueryRequest("When is the launch?"), WORKSPACE,
        AnswerProgress.NONE));
    assertThat(plain.executionMetadata().standaloneQuestion()).isNull();
    var failed = coordinator(false).answer(QueryCommand.direct(
        new ApiModels.QueryRequest("And its launch?", null, null, null, null, history, null), WORKSPACE, AnswerProgress.NONE));
    assertThat(searches.getLast().question()).isEqualTo("And its launch?");
    assertThat(failed.executionMetadata().standaloneQuestion()).isNull();
    assertThat(generations.getLast().noCache()).isFalse();
  }

  @Test
  void theAgentPlansAndAnswersTheStandaloneQuestion() {
    var response = coordinator(true).agentQuery(new ApiModels.AgentQueryRequest("And its launch?", null, null, null,
        history, null), WORKSPACE, AnswerProgress.NONE);
    assertThat(planned).containsExactly("When is the Helios launch?");
    assertThat(generations.getFirst().question()).isEqualTo("When is the Helios launch?");
    assertThat(response.executionMetadata().standaloneQuestion()).isEqualTo("When is the Helios launch?");
  }
}
