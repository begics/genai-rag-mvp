package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.metadata.DefaultUsage;

class ProviderUsageCallTest {
  private final ProviderUsageRecorder recorder = Mockito.mock(ProviderUsageRecorder.class);
  private final UUID id = UUID.randomUUID();

  @Test
  void recordsReturnedChatUsageAndPreservesResult() {
    when(recorder.start("chat", "model", false)).thenReturn(id);

    String result = ProviderUsageCall.execute(recorder, TraceOperations.noop(), "chat", "model", false, call -> {
      call.chat(new DefaultUsage(11, 7, 18));
      return "answer";
    });

    assertThat(result).isEqualTo("answer");
    verify(recorder).finish(id, true, 11L, 7L, null);
  }

  @Test
  void recordsFailureAndPreservesItsExceptionWhenTheLedgerFailsToo() {
    when(recorder.start("chat", "model", false)).thenReturn(id);
    var providerFailure = new IllegalStateException("provider unavailable");
    var ledgerFailure = new IllegalStateException("ledger unavailable");
    Mockito.doThrow(ledgerFailure).when(recorder).finish(id, false, null, null, null);

    assertThatThrownBy(() -> ProviderUsageCall.execute(
        recorder, TraceOperations.noop(), "chat", "model", false, call -> { throw providerFailure; }))
        .isSameAs(providerFailure)
        .satisfies(exception -> assertThat(exception.getSuppressed()).containsExactly(ledgerFailure));
  }

  @Test
  void doesNotRecordAProviderFailureWhenCompletingTheLedgerFails() {
    when(recorder.start("rerank", "model", true)).thenReturn(id);
    var ledgerFailure = new IllegalStateException("ledger unavailable");
    Mockito.doThrow(ledgerFailure).when(recorder).finish(id, true, 12L, 0L, null);

    assertThatThrownBy(() -> ProviderUsageCall.execute(recorder, TraceOperations.noop(),
        "rerank", "model", true, call -> { call.input(12); return "result"; }))
        .isSameAs(ledgerFailure);
    Mockito.verify(recorder, Mockito.never()).finish(id, false, 12L, 0L, null);
  }

  @Test
  void doesNotInvokeTheProviderWhenStartingTheLedgerFails() {
    var ledgerFailure = new IllegalStateException("ledger unavailable");
    when(recorder.start("chat", "model", false)).thenThrow(ledgerFailure);
    var invoked = new java.util.concurrent.atomic.AtomicBoolean();

    assertThatThrownBy(() -> ProviderUsageCall.execute(recorder, TraceOperations.noop(),
        "chat", "model", false, call -> { invoked.set(true); return "result"; }))
        .isSameAs(ledgerFailure);
    assertThat(invoked).isFalse();
    Mockito.verify(recorder, Mockito.never()).finish(
        Mockito.any(), Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.any());
  }

  @Test
  void countsTrackedInvocationsOnFailureAndRejectsInvalidTracking() {
    when(recorder.start("transcription", "model", false)).thenReturn(id);
    assertThatThrownBy(() -> ProviderUsageCall.execute(recorder, TraceOperations.noop(),
        "transcription", "model", false, call -> {
          assertThatThrownBy(call::httpClientInvocation).isInstanceOf(IllegalStateException.class);
          call.trackHttpClientInvocations();
          assertThatThrownBy(call::trackHttpClientInvocations).isInstanceOf(IllegalStateException.class);
          call.httpClientInvocation();
          call.httpClientInvocation();
          throw new IllegalStateException("failure");
        })).hasMessage("failure");
    verify(recorder).finish(id, false, null, null, 2L);
  }
}
