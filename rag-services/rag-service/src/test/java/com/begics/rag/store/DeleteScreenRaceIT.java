package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Deleting a file and screening it at the same time: whichever takes the file's lock first decides, and the other
 * sees its result. Screening never creates a job for a file whose delete has committed.
 */
class DeleteScreenRaceIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private JdbcTemplate jdbc;
  private IndexingJobStore jobs;
  private TransactionTemplate transactions;
  private UUID workspace;
  private String key;
  private final ExecutorService executor = Executors.newFixedThreadPool(2);

  @BeforeEach
  void storedFile() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    jobs = new IndexingJobStore(jdbc);
    transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    workspace = StoreTestData.workspace(jdbc, "race");
    key = "uploads/" + workspace + "/report.pdf";
  }

  @AfterEach
  void stop() {
    executor.shutdownNow();
  }

  /** The part of a delete that matters here: take the file's lock and leave a pending deletion before commit. */
  private void deleteHoldingTheLock(CountDownLatch lockHeld, CountDownLatch commit) {
    transactions.executeWithoutResult(status -> {
      jobs.lockObjectKey(key);
      jdbc.update("insert into pending_object_deletions(object_key) values (?) on conflict do nothing", key);
      lockHeld.countDown();
      await(commit);
    });
  }

  @Test
  void screeningWaitsForADeleteInProgressAndThenRefusesWithoutCreatingAJob() throws Exception {
    CountDownLatch lockHeld = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    Future<?> delete = executor.submit(() -> deleteHoldingTheLock(lockHeld, commit));
    assertThat(lockHeld.await(5, TimeUnit.SECONDS)).isTrue();

    Future<IndexingJobStore.IndexingJob> screening = executor.submit(
        () -> jobs.createForStoredObject(workspace, key, "alice", null, null, () -> {}));
    assertThatThrownBy(() -> screening.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

    commit.countDown();
    delete.get(5, TimeUnit.SECONDS);
    assertThatThrownBy(() -> screening.get(5, TimeUnit.SECONDS))
        .hasCauseInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("409")
        .hasMessageContaining("being deleted");
    assertThat(jobs.hasActiveObjectKey(workspace, key)).isFalse();
  }

  @Test
  void aDeleteWaitsForScreeningInProgressAndThenSeesTheActiveJob() throws Exception {
    CountDownLatch checking = new CountDownLatch(1);
    CountDownLatch finishCheck = new CountDownLatch(1);
    Future<IndexingJobStore.IndexingJob> screening = executor.submit(() -> jobs.createForStoredObject(
        workspace, key, "alice", null, null, () -> {
          checking.countDown(); // the size check runs under the lock, like a slow object-store call
          await(finishCheck);
        }));
    assertThat(checking.await(5, TimeUnit.SECONDS)).isTrue();

    Future<Boolean> delete = executor.submit(() -> transactions.execute(status -> {
      jobs.lockObjectKey(key);
      return jobs.hasActiveObjectKey(workspace, key);
    }));
    assertThatThrownBy(() -> delete.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

    finishCheck.countDown();
    assertThat(screening.get(5, TimeUnit.SECONDS).status()).isEqualTo("QUEUED");
    assertThat(delete.get(5, TimeUnit.SECONDS)).as("the delete must see the job and refuse").isTrue();
  }

  @Test
  void screeningAStoredFileWithNoDeletePendingCreatesTheJobAfterTheCheck() {
    boolean[] checked = {false};
    var job = jobs.createForStoredObject(workspace, key, "alice", null, "key-1", () -> checked[0] = true);

    assertThat(checked[0]).isTrue();
    assertThat(job.status()).isEqualTo("QUEUED");
    assertThat(jobs.hasActiveObjectKey(workspace, key)).isTrue();
  }

  @Test
  void aFailedCheckCreatesNoJobAndReleasesTheLock() {
    assertThatThrownBy(() -> jobs.createForStoredObject(workspace, key, "alice", null, null, () -> {
      throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "S3 object not found");
    })).isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");

    assertThat(jobs.hasActiveObjectKey(workspace, key)).isFalse();
    Boolean locked = transactions.execute(status -> {
      jobs.lockObjectKey(key); // would block if the failed request had kept the lock
      return Boolean.TRUE;
    });
    assertThat(locked).isTrue();
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new AssertionError("Timed out waiting for the other side of the race");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new AssertionError(exception);
    }
  }
}
