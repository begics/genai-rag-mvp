package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Request and record validation, and the pass-through read operations. */
class RagasEvaluationServiceValidationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String VALID = """
      {"user_input":"Q?","response":"A.","retrieved_contexts":["Evidence."],"reference":"R."}""";

  private final RagasEvaluationClient client = mock(RagasEvaluationClient.class);
  private final RagasEvaluationService service = new RagasEvaluationService(client);

  private void assertRejected(RagasEvaluationService.StartRequest request) {
    assertThatThrownBy(() -> service.start(UUID.randomUUID(), request))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    verifyNoInteractions(client);
  }

  private void assertRecordRejected(String json) throws Exception {
    assertRejected(new RagasEvaluationService.StartRequest("set", List.of(JSON.readTree(json))));
  }

  @Test
  void rejectsMissingBlankOrOversizedRequests() throws Exception {
    JsonNode valid = JSON.readTree(VALID);
    assertRejected(null);
    assertRejected(new RagasEvaluationService.StartRequest(null, List.of(valid)));
    assertRejected(new RagasEvaluationService.StartRequest("  ", List.of(valid)));
    assertRejected(new RagasEvaluationService.StartRequest("d".repeat(121), List.of(valid)));
    assertRejected(new RagasEvaluationService.StartRequest("set", null));
    assertRejected(new RagasEvaluationService.StartRequest("set", List.of()));
    List<JsonNode> tooMany = new ArrayList<>();
    for (int i = 0; i < 1_001; i++) {
      tooMany.add(valid);
    }
    assertRejected(new RagasEvaluationService.StartRequest("set", tooMany));
  }

  @Test
  void rejectsRecordsThatAreNotObjectsWithTheExactRequiredFields() throws Exception {
    assertRejected(new RagasEvaluationService.StartRequest("set", java.util.Collections.singletonList(null)));
    assertRecordRejected("[]");
    assertRecordRejected("\"text\"");
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":\"A.\",\"retrieved_contexts\":[\"E\"],\"other\":\"R.\"}");
  }

  @Test
  void rejectsTextFieldsThatAreBlankOrNotText() throws Exception {
    assertRecordRejected("{\"user_input\":\" \",\"response\":\"A.\",\"retrieved_contexts\":[\"E\"],\"reference\":\"R.\"}");
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":3,\"retrieved_contexts\":[\"E\"],\"reference\":\"R.\"}");
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":\"A.\",\"retrieved_contexts\":[\"E\"],\"reference\":null}");
  }

  @Test
  void rejectsContextsThatAreMissingEmptyOrNotText() throws Exception {
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":\"A.\",\"retrieved_contexts\":\"E\",\"reference\":\"R.\"}");
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":\"A.\",\"retrieved_contexts\":[],\"reference\":\"R.\"}");
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":\"A.\",\"retrieved_contexts\":[\" \"],\"reference\":\"R.\"}");
    assertRecordRejected("{\"user_input\":\"Q?\",\"response\":\"A.\",\"retrieved_contexts\":[1],\"reference\":\"R.\"}");
  }

  @Test
  void listsAndFetchesRunsForTheWorkspace() throws Exception {
    UUID workspace = UUID.randomUUID();
    UUID job = UUID.randomUUID();
    JsonNode listed = JSON.readTree("[]");
    JsonNode fetched = JSON.readTree("{\"id\":\"job\"}");
    when(client.list(workspace)).thenReturn(listed);
    when(client.get(workspace, job)).thenReturn(fetched);

    assertThat(service.list(workspace)).isSameAs(listed);
    assertThat(service.get(workspace, job)).isSameAs(fetched);
    verify(client).list(workspace);
    verify(client).get(workspace, job);
  }
}
