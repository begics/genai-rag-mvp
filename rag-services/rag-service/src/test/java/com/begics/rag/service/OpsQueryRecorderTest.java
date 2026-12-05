package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.begics.rag.store.OpsMetricsStore;
import com.begics.rag.observability.QueryDiagnosticContext;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class OpsQueryRecorderTest {
  private final OpsMetricsStore store = mock(OpsMetricsStore.class);
  private final OpsQueryRecorder recorder = new OpsQueryRecorder(store);
  private final UUID workspace = UUID.randomUUID();

  @Test
  void recordsSuccessfulExecution() {
    assertThat(recorder.measure(workspace, () -> "answer")).isEqualTo("answer");
    verify(store).record(eq(workspace), anyLong(), eq(true), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void recordsFailureAndPropagatesOriginalExceptionEvenIfRecordingFails() {
    var original = new IllegalStateException("query failed");
    doThrow(new DataAccessResourceFailureException("database unavailable"))
        .when(store).record(eq(workspace), anyLong(), eq(false), isNull(), isNull(), isNull(), any(java.util.UUID.class));
    assertThatThrownBy(() -> recorder.measure(workspace, () -> { throw original; }))
        .isSameAs(original);
    verify(store).record(eq(workspace), anyLong(), eq(false), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void preservesSuccessfulResultWhenRecordingFails() {
    doThrow(new DataAccessResourceFailureException("database unavailable"))
        .when(store).record(eq(workspace), anyLong(), eq(true), isNull(), isNull(), isNull(), any(java.util.UUID.class));
    assertThat(recorder.measure(workspace, () -> "answer")).isEqualTo("answer");
  }

  @Test
  void associatesOnlyDiagnosticsFromTheCurrentExecutionIncludingFailures() {
    UUID diagnostic = UUID.randomUUID();
    assertThatThrownBy(() -> recorder.measure(workspace, () -> {
      QueryDiagnosticContext.recorded(diagnostic);
      throw new IllegalStateException("failure");
    })).isInstanceOf(IllegalStateException.class);
    verify(store).record(eq(workspace), anyLong(), eq(false), eq(diagnostic), isNull(), isNull(), any(java.util.UUID.class));
    recorder.measure(workspace, () -> "next");
    verify(store).record(eq(workspace), anyLong(), eq(true), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void restoresTheOuterExecutionWhenMeasurementsAreNested() {
    UUID outer = UUID.randomUUID();
    UUID inner = UUID.randomUUID();
    recorder.measure(workspace, () -> {
      QueryDiagnosticContext.recorded(outer);
      recorder.measure(workspace, () -> {
        QueryDiagnosticContext.recorded(inner);
        return "inner";
      });
      return "outer";
    });
    verify(store).record(eq(workspace), anyLong(), eq(true), eq(inner), isNull(), isNull(), any(java.util.UUID.class));
    verify(store).record(eq(workspace), anyLong(), eq(true), eq(outer), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void recordsMostSpecificFailedStageWithoutLeakingToTheNextQuery() {
    var failure = new IllegalStateException("failure");
    assertThatThrownBy(() -> recorder.measure(workspace, () ->
        QueryDiagnosticContext.stage("search", () ->
            QueryDiagnosticContext.stage("rerank", () -> { throw failure; }))))
        .isSameAs(failure);
    verify(store).record(eq(workspace), anyLong(), eq(false), isNull(), eq("rerank"), any(Long.class), any(java.util.UUID.class));
    recorder.measure(workspace, () -> "next");
    verify(store).record(eq(workspace), anyLong(), eq(true), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void recoveredStageFailureIsNotReportedOnSuccessfulQuery() {
    recorder.measure(workspace, () -> {
      try {
        QueryDiagnosticContext.stage("plan", () -> { throw new IllegalStateException("recovered"); });
      } catch (IllegalStateException ignored) {
        return "recovered";
      }
      return "unexpected";
    });
    verify(store).record(eq(workspace), anyLong(), eq(true), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void doesNotAttributeAnUnrelatedFailureToARecoveredStage() {
    assertThatThrownBy(() -> recorder.measure(workspace, () -> {
      try {
        QueryDiagnosticContext.stage("plan", () -> { throw new IllegalStateException("recovered"); });
      } catch (IllegalStateException ignored) {
        throw new IllegalArgumentException("different failure");
      }
      return "unexpected";
    })).isInstanceOf(IllegalArgumentException.class);
    verify(store).record(eq(workspace), anyLong(), eq(false), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void cyclicExceptionCausesDoNotPreventRecordingAnUnrelatedFailure() {
    var first = new IllegalStateException("first");
    var second = new IllegalArgumentException("second", first);
    first.initCause(second);
    assertThatThrownBy(() -> recorder.measure(workspace, () -> {
      try {
        QueryDiagnosticContext.stage("plan", () -> { throw new IllegalStateException("recovered"); });
      } catch (IllegalStateException ignored) {
        throw first;
      }
      return "unexpected";
    })).isSameAs(first);
    verify(store).record(eq(workspace), anyLong(), eq(false), isNull(), isNull(), isNull(), any(java.util.UUID.class));
  }

  @Test
  void delegatesRetentionCleanup() {
    recorder.deleteExpired();
    verify(store).deleteExpired();
  }
}
