package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.failure.ApprovalConflictException;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.preparation.IndexingJobWorker;
import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Two reviewers acting on one job at once: exactly one wins, the other gets a 409 that names the new state. */
class IndexingJobApprovalRaceIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private IndexingJobStore jobs;
  private IndexingJobService service;
  private UUID workspace;
  private UUID jobId;

  @BeforeEach
  void awaitingApproval() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    jobs = new IndexingJobStore(jdbc);
    service = new IndexingJobService(jobs, mock(IndexingJobWorker.class), mock(S3DocumentReader.class));
    workspace = StoreTestData.workspace(jdbc, "race");
    var job = jobs.create(workspace, "review.txt", null, "text");
    jobs.awaitApproval(jobs.claim(job.id()).orElseThrow(), "content-ref", "[]");
    jobId = job.id();
  }

  @Test
  void twoConcurrentApprovesHaveOneWinnerAndOneConflict() throws Exception {
    List<Object> outcomes = race(
        () -> service.approve(jobId, workspace, "alice"), () -> service.approve(jobId, workspace, "bob"));

    assertExactlyOneWinner(outcomes);
    assertThat(jobs.get(jobId, workspace)).get().satisfies(job -> {
      assertThat(job.status()).isNotEqualTo("AWAITING_APPROVAL");
      assertThat(job.reviewedBy()).isIn("alice", "bob");
    });
  }

  @Test
  void anApproveAndARejectHaveOneWinnerAndOneConflict() throws Exception {
    List<Object> outcomes = race(
        () -> service.approve(jobId, workspace, "alice"), () -> service.reject(jobId, workspace, "bob"));

    assertExactlyOneWinner(outcomes);
    var job = jobs.get(jobId, workspace).orElseThrow();
    assertThat(job.status()).isNotEqualTo("AWAITING_APPROVAL");
    ApprovalConflictException loser = outcomes.stream().filter(ApprovalConflictException.class::isInstance)
        .map(ApprovalConflictException.class::cast).findFirst().orElseThrow();
    assertThat(loser.problemProperties()).containsEntry("reviewedBy", job.reviewedBy());
  }

  private void assertExactlyOneWinner(List<Object> outcomes) {
    assertThat(outcomes).hasSize(2);
    assertThat(outcomes.stream().filter(ApprovalConflictException.class::isInstance)).hasSize(1);
    assertThat(outcomes.stream().filter(o -> !(o instanceof Throwable))).hasSize(1);
    ApprovalConflictException loser = outcomes.stream().filter(ApprovalConflictException.class::isInstance)
        .map(ApprovalConflictException.class::cast).findFirst().orElseThrow();
    assertThat(loser.getStatusCode().value()).isEqualTo(409);
    assertThat(loser.getReason()).isEqualTo("This job is not awaiting approval");
    assertThat(loser.problemProperties()).containsKey("currentStatus");
    assertThat(loser.problemProperties().get("currentStatus")).isNotEqualTo("AWAITING_APPROVAL");
  }

  @SafeVarargs
  private static List<Object> race(Callable<?>... actions) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(actions.length);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Object>> futures = new ArrayList<>();
      for (Callable<?> action : actions) {
        futures.add(executor.submit(() -> {
          start.await();
          try {
            return action.call();
          } catch (RuntimeException failure) {
            return failure;
          }
        }));
      }
      start.countDown();
      List<Object> outcomes = new ArrayList<>();
      for (Future<Object> future : futures) outcomes.add(future.get(30, TimeUnit.SECONDS));
      return outcomes;
    } finally {
      executor.shutdownNow();
    }
  }
}
