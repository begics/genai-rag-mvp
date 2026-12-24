package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.model.ProviderIncidentReplay.Fault;
import com.begics.rag.model.ProviderIncidentReplay.Outcome;
import com.begics.rag.model.ProviderIncidentReplay.StepResult;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ProviderIncidentReplayTest {
  @Test
  void replaysRateLimit429Outage503IoFailureAndRecoversWithoutLeakingPermits() throws Exception {
    try (var replay = new ProviderIncidentReplay(0, 2, 0)) {
      replay.enqueue(
          Fault.OK,
          Fault.RATE_LIMIT_429,
          Fault.RATE_LIMIT_429,
          Fault.OUTAGE_503,
          Fault.IO_FAILURE,
          Fault.OK,
          Fault.OK);

      List<StepResult> steps = new ArrayList<>();
      steps.add(replay.runStep("baseline", 1, Fault.OK));
      steps.add(replay.runStep("rate_limit", 2, Fault.RATE_LIMIT_429));
      steps.add(replay.runStep("rate_limit", 3, Fault.RATE_LIMIT_429));
      steps.add(replay.runStep("outage_503", 4, Fault.OUTAGE_503));
      steps.add(replay.runStep("io_outage", 5, Fault.IO_FAILURE));
      steps.add(replay.runStep("recovery", 6, Fault.OK));
      steps.add(replay.runStep("recovery", 7, Fault.OK));

      assertThat(steps.get(0).outcome()).isEqualTo(Outcome.ANSWERED);
      assertThat(steps.get(1).outcome()).isEqualTo(Outcome.RATE_LIMITED_503);
      assertThat(steps.get(2).outcome()).isEqualTo(Outcome.RATE_LIMITED_503);
      // An outage and a dropped connection are retryable 503 answers, not internal errors.
      assertThat(steps.get(3).outcome()).isEqualTo(Outcome.UNAVAILABLE_503);
      assertThat(steps.get(3).detail()).doesNotContain("upstream-secret-node-down");
      assertThat(steps.get(4).outcome()).isEqualTo(Outcome.UNAVAILABLE_503);
      assertThat(steps.get(5).outcome()).isEqualTo(Outcome.ANSWERED);
      assertThat(steps.get(6).outcome()).isEqualTo(Outcome.ANSWERED);

      for (StepResult step : steps) {
        assertThat(step.metrics().active()).isZero();
        assertThat(step.httpAttempts()).isEqualTo(1);
      }

      var metrics = replay.snapshot();
      assertThat(metrics.calls()).isEqualTo(7);
      assertThat(metrics.errors()).isEqualTo(4);
      assertThat(metrics.rateLimited()).isEqualTo(2);
      assertThat(metrics.rejected()).isZero();

      var report = replay.buildReport(steps);
      ProviderIncidentReplay.writeReport(report);
      assertThat(Files.exists(ProviderIncidentReplay.REPORT)).isTrue();
      String json = Files.readString(ProviderIncidentReplay.REPORT);
      assertThat(json).contains("\"rateLimited503\" : 2", "\"unavailable503\" : 2", "\"outageErrors\" : 0",
          "\"ioErrors\" : 0",
          "\"answered\" : 3", "\"finalActivePermits\" : 0.0");
    }
  }

  @Test
  void retriesTransient429WithSdkBackoffAndRecoversTransparently() throws Exception {
    try (var replay = new ProviderIncidentReplay(1, 2, 0)) {
      replay.enqueue(Fault.RATE_LIMIT_429, Fault.OK);

      StepResult step = replay.runStep("transient_429", 1, Fault.RATE_LIMIT_429);

      assertThat(step.outcome()).isEqualTo(Outcome.ANSWERED);
      assertThat(step.detail()).isEqualTo("Healthy response.");
      assertThat(step.httpAttempts()).isEqualTo(2);
      assertThat(step.metrics().calls()).isEqualTo(1);
      assertThat(step.metrics().errors()).isZero();
      assertThat(step.metrics().rateLimited()).isZero();
      assertThat(step.metrics().active()).isZero();
    }
  }

  @Test
  void rejectsExcessConcurrencyDuringSlowOutageAndRecoversAfterward() throws Exception {
    try (var replay = new ProviderIncidentReplay(0, 1, 250)) {
      replay.enqueue(Fault.SLOW_OUTAGE_503, Fault.OK);

      try (var executor = Executors.newSingleThreadExecutor()) {
        CountDownLatch started = new CountDownLatch(1);
        Future<StepResult> inFlight = executor.submit(() -> {
          started.countDown();
          return replay.runStep("slow_outage", 1, Fault.SLOW_OUTAGE_503);
        });
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        // Wait until the single concurrency permit is acquired by the slow outage call.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (replay.snapshot().active() < 1 && System.nanoTime() < deadline) {
          Thread.sleep(5);
        }
        assertThat(replay.snapshot().active()).isEqualTo(1);

        int attemptsDuringOutage = replay.totalServerAttempts();
        StepResult rejected = replay.runStep("concurrent_overflow", 2, Fault.OK);
        assertThat(rejected.outcome()).isEqualTo(Outcome.REJECTED_BUSY);
        assertThat(rejected.httpAttempts()).isZero();
        assertThat(replay.totalServerAttempts()).isEqualTo(attemptsDuringOutage);

        StepResult outage = inFlight.get(5, TimeUnit.SECONDS);
        assertThat(outage.outcome()).isEqualTo(Outcome.UNAVAILABLE_503);
      }

      assertThat(replay.snapshot().rejected()).isEqualTo(1);
      assertThat(replay.snapshot().active()).isZero();

      StepResult recovery = replay.runStep("recovery", 3, Fault.OK);
      assertThat(recovery.outcome()).isEqualTo(Outcome.ANSWERED);
      assertThat(recovery.metrics().active()).isZero();
    }
  }
}
