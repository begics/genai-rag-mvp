package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.store.QueryDiagnosticsStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class QueryDiagnosticsServiceTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final UUID ID = UUID.randomUUID();
  private final QueryDiagnosticsStore store = mock(QueryDiagnosticsStore.class);
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final QueryDiagnosticsService service = new QueryDiagnosticsService(store, mapper);

  @Test
  void readsTheRecordedQuestionAndAnswerBack() {
    var response = new ApiModels.QueryResponse("Hold it [1].",
        List.of(new ApiModels.SourceReference("d", "a.pdf", 0, "x", null)),
        new ApiModels.ExecutionMetadata("m", null, "g", false, ID, "t", "SUPPORTED"));
    when(store.find(WORKSPACE, ID)).thenReturn(Optional.of(
        mapper.writeValueAsString(Map.of("question", "How?", "response", response))));

    assertThat(service.answered(WORKSPACE, ID)).isEqualTo(new QueryDiagnosticsService.Answered("How?", response));
  }

  @Test
  void aRecordWithoutAnAnswerOrFromAnotherWorkspaceIsNotFound() {
    when(store.find(WORKSPACE, ID)).thenReturn(Optional.of("{\"question\":\"How?\",\"response\":null}"));

    assertThatThrownBy(() -> service.answered(WORKSPACE, ID))
        .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    assertThatThrownBy(() -> service.answered(UUID.randomUUID(), ID))
        .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
  }
}
