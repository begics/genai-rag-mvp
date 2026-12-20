package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.AnswerProgress;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class RagControllerTest {
  private static final UUID WORKSPACE = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final String QUESTION = "{\"question\":\"How do I reset?\"}";

  private final QueryCoordinator coordinator = Mockito.mock(QueryCoordinator.class);
  private final WorkspaceAccessService workspaces = Mockito.mock(WorkspaceAccessService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
      new RagController(coordinator, workspaces, JsonMapper.builder().build(),
          new com.begics.rag.service.OpsQueryRecorder(Mockito.mock(com.begics.rag.store.OpsMetricsStore.class))))
      .setControllerAdvice(new ValidationAdvice()).build();

  @Test
  void rejectsBlankQueries() throws Exception {
    mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON)
        .content("{\"question\":\" \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid request"));
  }

  @Test
  void rejectsOversizedQueries() throws Exception {
    String oversizedQuestion = "x".repeat(10_001);
    mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON)
        .content("{\"question\":\"" + oversizedQuestion + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid request"));
  }

  @Test
  void passesEarlierTurnsAndTheNoCacheFlagAndRejectsTooMuchHistory() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class))).thenReturn(new ApiModels.QueryResponse("ok", List.of()));
    mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON).content(
            "{\"question\":\"And its price?\",\"noCache\":true,\"history\":[{\"question\":\"What is Helios?\",\"answer\":\"A satellite.\"}]}"))
        .andExpect(status().isOk());
    var command = org.mockito.ArgumentCaptor.forClass(QueryCommand.class);
    org.mockito.Mockito.verify(coordinator).answer(command.capture());
    org.assertj.core.api.Assertions.assertThat(command.getValue().history())
        .containsExactly(new ApiModels.ConversationTurn("What is Helios?", "A satellite."));
    org.assertj.core.api.Assertions.assertThat(command.getValue().noCache()).isTrue();

    String turn = "{\"question\":\"q\",\"answer\":\"a\"}";
    for (String bad : List.of(
        "{\"question\":\"x\",\"history\":[" + String.join(",", turn, turn, turn, turn) + "]}",
        "{\"question\":\"x\",\"history\":[{\"question\":\" \",\"answer\":\"a\"}]}",
        "{\"question\":\"x\",\"history\":[{\"question\":\"" + "q".repeat(2_001) + "\",\"answer\":\"a\"}]}",
        "{\"question\":\"x\",\"history\":[{\"question\":\"q\",\"answer\":\"" + "a".repeat(2_001) + "\"}]}")) {
      mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON).content(bad))
          .andExpect(status().isBadRequest());
    }
  }

  @Test
  void passesMentionedDocumentsAndThePresetAndRejectsTooManyOrUnknownOnes() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class))).thenReturn(new ApiModels.QueryResponse("ok", List.of()));
    mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON).content(
            "{\"question\":\"q\",\"sources\":[\"a.txt\",\"uploads/w/b.txt\"],\"preset\":\"deep\"}"))
        .andExpect(status().isOk());
    var command = org.mockito.ArgumentCaptor.forClass(QueryCommand.class);
    org.mockito.Mockito.verify(coordinator).answer(command.capture());
    org.assertj.core.api.Assertions.assertThat(command.getValue().filter().sources()).containsExactly("a.txt", "uploads/w/b.txt");
    org.assertj.core.api.Assertions.assertThat(command.getValue().preset()).isEqualTo(com.begics.rag.retrieval.AnswerPreset.DEEP);

    String eleven = String.join(",", java.util.Collections.nCopies(11, "\"x\""));
    for (String bad : List.of("{\"question\":\"q\",\"sources\":[" + eleven + "]}",
        "{\"question\":\"q\",\"sources\":[\"" + "x".repeat(501) + "\"]}",
        "{\"question\":\"q\",\"preset\":\"turbo\"}")) {
      mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON).content(bad))
          .andExpect(status().isBadRequest());
    }
  }

  @Test
  void streamsTheDraftAndThenTheVerifiedResult() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class)))
        .thenAnswer(invocation -> {
          AnswerProgress progress = invocation.<QueryCommand>getArgument(0).progress();
          progress.draft("Reset ");
          progress.draft("it.\nTwice.");
          return new ApiModels.QueryResponse("I could not verify that.", List.of());
        });

    String body = mvc.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Type", "text/event-stream;charset=UTF-8"))
        .andExpect(header().string("X-Accel-Buffering", "no"))
        .andReturn().getResponse().getContentAsString();

    assertThat(body).isEqualTo("""
        event: draft
        data: {"text":"Reset "}

        event: draft
        data: {"text":"it.\\nTwice."}

        event: result
        data: {"answer":"I could not verify that.","sources":[],"executionMetadata":null}

        """);
  }

  @Test
  void answersWithTheNormalHttpErrorWhenTheQueryFailsBeforeAnyProgress() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class)))
        .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question is not allowed"));

    mvc.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
        .andExpect(status().isBadRequest());
  }

  @Test
  void endsAStartedStreamWithAnErrorEventThatDoesNotLeakInternals() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class)))
        .thenAnswer(invocation -> {
          invocation.<QueryCommand>getArgument(0).progress().draft("Reset");
          throw new IllegalStateException("jdbc:postgresql://secret-host/rag");
        });

    String body = mvc.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    assertThat(body).contains("event: error").contains("\"status\":500").doesNotContain("secret-host")
        .doesNotContain("event: result");
  }

  @Test
  void afterTheResultAStreamSendsSuggestedFollowUpsForTheResolvedQuestion() throws Exception {
    com.begics.rag.service.FollowUpSuggestions suggestions = Mockito.mock(com.begics.rag.service.FollowUpSuggestions.class);
    MockMvc withSuggestions = MockMvcBuilders.standaloneSetup(new RagController(coordinator, workspaces,
        JsonMapper.builder().build(),
        new com.begics.rag.service.OpsQueryRecorder(Mockito.mock(com.begics.rag.store.OpsMetricsStore.class)),
        suggestions)).build();
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    var sources = List.of(new ApiModels.SourceReference("d", "a.pdf", 0, "reset", null));
    var metadata = new ApiModels.ExecutionMetadata("m", null, "g", false, null, null, "SUPPORTED", null,
        "How do I reset the router?");
    when(coordinator.answer(any(QueryCommand.class)))
        .thenReturn(new ApiModels.QueryResponse("Hold the button [1].", sources, metadata));
    when(suggestions.suggest("How do I reset the router?", "Hold the button [1].", sources, metadata))
        .thenReturn(List.of("How long do I hold it?"));

    String body = withSuggestions.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON)
            .content(QUESTION))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    assertThat(body.indexOf("event: result")).isGreaterThanOrEqualTo(0)
        .isLessThan(body.indexOf("event: followups"));
    assertThat(body).endsWith("event: followups\ndata: {\"questions\":[\"How long do I hold it?\"]}\n\n");
  }

  @Test
  void aFailingSuggestionNeverTurnsACompleteAnswerIntoAnError() throws Exception {
    com.begics.rag.service.FollowUpSuggestions suggestions = Mockito.mock(com.begics.rag.service.FollowUpSuggestions.class);
    MockMvc withSuggestions = MockMvcBuilders.standaloneSetup(new RagController(coordinator, workspaces,
        JsonMapper.builder().build(),
        new com.begics.rag.service.OpsQueryRecorder(Mockito.mock(com.begics.rag.store.OpsMetricsStore.class)),
        suggestions)).build();
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(coordinator.answer(any(QueryCommand.class))).thenReturn(new ApiModels.QueryResponse("Answer.", List.of()));
    when(suggestions.suggest(any(), any(), any(), any())).thenThrow(new IllegalStateException("boom"));

    String body = withSuggestions.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON)
            .content(QUESTION))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    assertThat(body).contains("event: result").doesNotContain("event: error").doesNotContain("event: followups");
  }

  @RestControllerAdvice
  static class ValidationAdvice {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> invalid() {
      return ResponseEntity.badRequest().body(Map.of("error", "invalid request"));
    }
  }
}
