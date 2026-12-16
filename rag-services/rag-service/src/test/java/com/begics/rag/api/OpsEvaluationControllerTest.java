package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.quality.EvaluationCollectorService;
import com.begics.rag.quality.EvaluationDatasetCatalog;
import com.begics.rag.quality.EvaluationRunStore;
import com.begics.rag.service.WorkspaceAccessService;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

class OpsEvaluationControllerTest {
  private final EvaluationCollectorService evaluations = Mockito.mock(EvaluationCollectorService.class);
  private final WorkspaceAccessService workspaces = Mockito.mock(WorkspaceAccessService.class);
  private final OpsEvaluationController controller = new OpsEvaluationController(evaluations, workspaces);
  private final TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "n/a");
  private final UUID workspace = UUID.randomUUID();

  private EvaluationRunStore.RunSummary run() {
    return new EvaluationRunStore.RunSummary(UUID.randomUUID(), workspace, "hslu",
        EvaluationDatasetCatalog.Mode.RAGAS, "QUEUED", Instant.now(), null, null, 0, 0,
        null, null, null, null, null, null, null);
  }

  @Test
  void listsDatasetsAndTheWorkspaceRuns() {
    var datasets = List.of(new EvaluationDatasetCatalog.DatasetSummary(
        "hslu", "HSLU", EvaluationDatasetCatalog.Mode.RAGAS, 1, 2, true));
    var runs = List.of(run());
    when(evaluations.datasets()).thenReturn(datasets);
    when(workspaces.resolve(alice, "ws")).thenReturn(workspace);
    when(evaluations.list(workspace)).thenReturn(runs);

    assertThat(controller.datasets()).isSameAs(datasets);
    assertThat(controller.runs(alice, "ws")).isSameAs(runs);
  }

  @Test
  void returnsARunOrNotFound() {
    var run = run();
    when(workspaces.resolve(alice, null)).thenReturn(workspace);
    when(evaluations.get(workspace, run.id())).thenReturn(run);
    UUID missing = UUID.randomUUID();
    when(evaluations.get(workspace, missing)).thenThrow(new NoSuchElementException("gone"));

    assertThat(controller.run(alice, null, run.id())).isSameAs(run);
    assertThatThrownBy(() -> controller.run(alice, null, missing))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
  }

  @Test
  void startsARunAsTheSignedInUserAndMapsInvalidRequestsToBadRequest() {
    var run = run();
    when(workspaces.resolve(alice, null)).thenReturn(workspace);
    when(evaluations.start("alice", workspace, "hslu", true)).thenReturn(run);
    when(evaluations.start("alice", workspace, "nope", true))
        .thenThrow(new IllegalArgumentException("Unknown evaluation dataset"));

    assertThat(controller.start(alice, null, new OpsEvaluationController.StartRequest("hslu", true)))
        .isSameAs(run);
    assertThatThrownBy(() -> controller.start(alice, null, new OpsEvaluationController.StartRequest("nope", true)))
        .isInstanceOfSatisfying(ResponseStatusException.class, failure -> {
          assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(failure.getReason()).isEqualTo("Unknown evaluation dataset");
        });
    verify(evaluations).start("alice", workspace, "hslu", true);
  }
}
