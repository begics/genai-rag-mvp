package com.begics.rag.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class AuditHeadLogTest {
  private final AuditTrail trail = mock(AuditTrail.class);
  private final AuditHeadLog log = new AuditHeadLog(trail);

  @Test
  void writesEachNewHeadOnceAndSurvivesADatabaseFailure(CapturedOutput output) {
    when(trail.recent(1)).thenReturn(List.of(), List.of(event(7, "aa")), List.of(event(7, "aa")), List.of(event(8, "bb")))
        .thenThrow(new IllegalStateException("down"));
    for (int i = 0; i < 5; i++) {
      log.record();
    }
    assertThat(output.getOut()).containsOnlyOnce("head id=7 hash=aa").containsOnlyOnce("head id=8 hash=bb")
        .contains("Could not read the audit chain head");
  }

  private static AuditTrail.Event event(long id, String hash) {
    return new AuditTrail.Event(id, Instant.EPOCH, "alice", null, "POST", "/api/query", 200, AuditTrail.GENESIS, hash);
  }
}
