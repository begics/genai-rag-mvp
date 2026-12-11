package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RagasEvaluationServiceTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final RagasEvaluationClient client = Mockito.mock(RagasEvaluationClient.class);
  private final RagasEvaluationService service = new RagasEvaluationService(client);

  @Test
  void startsValidatedRecordsForTheWorkspace() throws Exception {
    UUID workspace = UUID.randomUUID();
    JsonNode response = JSON.readTree("{\"id\":\"job-1\",\"status\":\"QUEUED\"}");
    JsonNode record = JSON.readTree("""
        {"user_input":"Question?","response":"Answer.",
         "retrieved_contexts":["Evidence."],"reference":"Reference."}
        """);
    when(client.start(eq(workspace), eq("hslu"), any())).thenReturn(response);

    assertThat(service.start(workspace, new RagasEvaluationService.StartRequest(
        " hslu ", List.of(record)))).isSameAs(response);

    verify(client).start(workspace, "hslu", List.of(record));
  }

  @Test
  void rejectsMalformedRecordsBeforeCallingService() throws Exception {
    JsonNode missingReference = JSON.readTree("""
        {"user_input":"Question?","response":"Answer.","retrieved_contexts":["Evidence."]}
        """);

    assertThatThrownBy(() -> service.start(UUID.randomUUID(),
        new RagasEvaluationService.StartRequest("broken", List.of(missingReference))))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    Mockito.verifyNoInteractions(client);
  }

  @Test
  void rejectsAdditionalRecordFieldsAndOversizedRuns() throws Exception {
    JsonNode additionalField = JSON.readTree("""
        {"user_input":"Question?","response":"Answer.","retrieved_contexts":["Evidence."],
         "reference":"Reference.","secret":"not allowed"}
        """);
    assertThatThrownBy(() -> service.start(UUID.randomUUID(),
        new RagasEvaluationService.StartRequest("broken", List.of(additionalField))))
        .isInstanceOf(ResponseStatusException.class);

    assertThatThrownBy(() -> service.start(UUID.randomUUID(),
        new RagasEvaluationService.StartRequest("large",
            java.util.Collections.nCopies(1001, additionalField))))
        .isInstanceOf(ResponseStatusException.class);
    Mockito.verifyNoInteractions(client);
  }
}
