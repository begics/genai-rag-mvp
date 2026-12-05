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
import com.begics.rag.service.RagService;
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

  private final RagService service = Mockito.mock(RagService.class);
  private final WorkspaceAccessService workspaces = Mockito.mock(WorkspaceAccessService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
      new RagController(service, workspaces, JsonMapper.builder().build(),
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
  void streamsTheDraftAndThenTheVerifiedResult() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(service.query(any(ApiModels.QueryRequest.class), eq(WORKSPACE), any(AnswerProgress.class)))
        .thenAnswer(invocation -> {
          AnswerProgress progress = invocation.getArgument(2);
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
    when(service.query(any(ApiModels.QueryRequest.class), eq(WORKSPACE), any(AnswerProgress.class)))
        .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question is not allowed"));

    mvc.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
        .andExpect(status().isBadRequest());
  }

  @Test
  void endsAStartedStreamWithAnErrorEventThatDoesNotLeakInternals() throws Exception {
    when(workspaces.resolve(any(), any())).thenReturn(WORKSPACE);
    when(service.query(any(ApiModels.QueryRequest.class), eq(WORKSPACE), any(AnswerProgress.class)))
        .thenAnswer(invocation -> {
          invocation.<AnswerProgress>getArgument(2).draft("Reset");
          throw new IllegalStateException("jdbc:postgresql://secret-host/rag");
        });

    String body = mvc.perform(post("/api/query/stream").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    assertThat(body).contains("event: error").contains("\"status\":500").doesNotContain("secret-host")
        .doesNotContain("event: result");
  }

  @RestControllerAdvice
  static class ValidationAdvice {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> invalid() {
      return ResponseEntity.badRequest().body(Map.of("error", "invalid request"));
    }
  }
}
