package com.begics.rag.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.store.IndexingJobStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class DemoAdmissionIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag").withUsername("rag").withPassword("rag");
  private DataSource source;
  private JdbcTemplate jdbc;
  private DemoAdmission guard;

  @BeforeEach
  void setup() {
    source = MigratedDatabase.reset(POSTGRES, 3);
    jdbc = new JdbcTemplate(source);
    guard = new DemoAdmission(source, 3, Duration.ofMinutes(15), 2, 1, 6);
  }

  @Test
  void atomicallyAdmitsOnlyThreeDistinctUsersAcrossInstances() throws Exception {
    var otherInstance = new DemoAdmission(source, 3, Duration.ofMinutes(15), 2, 1, 6);
    var start = new CountDownLatch(1);
    var executor = Executors.newFixedThreadPool(4);
    var futures = new ArrayList<java.util.concurrent.Future<DemoAdmission.Lease>>();
    try {
      for (int i = 0; i < 4; i++) {
        int user = i;
        futures.add(executor.submit(() -> {
          start.await();
          try {
            return (user % 2 == 0 ? guard : otherInstance).acquire("user-" + user, false);
          } catch (DemoAdmission.Rejected rejected) {
            assertThat(rejected.status()).isEqualTo(503);
            return null;
          }
        }));
      }
      start.countDown();
      List<DemoAdmission.Lease> leases = new ArrayList<>();
      for (var future : futures) {
        var lease = future.get(20, TimeUnit.SECONDS);
        if (lease != null) leases.add(lease);
      }
      assertThat(leases).hasSize(3);
      assertThat(jdbc.queryForObject("select count(*) from demo_active_users", Integer.class)).isEqualTo(3);
      leases.forEach(DemoAdmission.Lease::close);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void protectsLongRequestsAndExpiresInactiveUsersWithoutBreakingOtherTabs() throws Exception {
    var first = guard.acquire("alice", false);
    try (var second = guard.acquire("alice", false);
         var bob = guard.acquire("bob", false);
         var carol = guard.acquire("carol", false)) {
      jdbc.update("update demo_active_users set last_seen = now() - interval '1 hour'");
      assertThatThrownBy(() -> guard.acquire("dave", false))
          .isInstanceOf(DemoAdmission.Rejected.class).hasMessageContaining("demo is full");
      first.close();
      jdbc.update("update demo_active_users set last_seen = now() - interval '1 hour'");
      assertThatThrownBy(() -> guard.acquire("dave", false)).isInstanceOf(DemoAdmission.Rejected.class);
    }
    jdbc.update("update demo_active_users set last_seen = now() - interval '1 hour'");
    try (var dave = guard.acquire("dave", false)) {
      assertThat(jdbc.queryForObject("select count(*) from demo_active_users", Integer.class)).isEqualTo(1);
    }
  }

  @Test
  void combinesRateAndConcurrencyAcrossInstancesAndReleasesAfterCompletion() throws Exception {
    var otherInstance = new DemoAdmission(source, 3, Duration.ofMinutes(15), 2, 1, 6);
    try (var first = guard.acquire("alice", true)) {
      assertThatThrownBy(() -> otherInstance.acquire("alice", true))
          .isInstanceOfSatisfying(DemoAdmission.Rejected.class, error -> {
            assertThat(error.status()).isEqualTo(429);
            assertThat(error.getMessage()).contains("in progress");
          });
      try (var otherUser = otherInstance.acquire("bob", true)) {
        assertThat(otherUser).isNotNull();
      }
    }
    try (var second = otherInstance.acquire("alice", true)) {
      assertThat(second).isNotNull();
    }
    assertThatThrownBy(() -> guard.acquire("alice", true))
        .isInstanceOfSatisfying(DemoAdmission.Rejected.class, error -> {
          assertThat(error.status()).isEqualTo(429);
          assertThat(error.retrySeconds()).isBetween(1, 60);
          assertThat(error.getMessage()).contains("Wait");
        });
    jdbc.update("update demo_question_rates set window_start = now() - interval '61 seconds' where subject = 'alice'");
    try (var reset = guard.acquire("alice", true)) {
      assertThat(reset).isNotNull();
    }
  }

  @Test
  void removesOrphanedRequestRecordsAfterBackendDies() throws Exception {
    try (var lease = guard.acquire("alice", false)) {
      jdbc.update("insert into demo_active_requests(id, subject, backend_pid, lock_key, is_question) "
          + "values (gen_random_uuid(), 'alice', -1, 123, true)");
      try (var question = guard.acquire("alice", true)) {
        assertThat(question).isNotNull();
      }
      assertThat(jdbc.queryForObject("select count(*) from demo_active_requests", Integer.class)).isEqualTo(1);
    }
  }

  @Test
  void limitsConcurrentRequestsEvenForOneUser() throws Exception {
    var limited = new DemoAdmission(source, 3, Duration.ofMinutes(15), 2, 1, 1);
    try (var request = limited.acquire("alice", false)) {
      assertThatThrownBy(() -> limited.acquire("alice", false))
          .isInstanceOfSatisfying(DemoAdmission.Rejected.class, error -> {
            assertThat(error.status()).isEqualTo(503);
            assertThat(error.getMessage()).contains("Wait for current work");
          });
    }
    try (var request = limited.acquire("alice", false)) {
      assertThat(request).isNotNull();
    }
  }

  @Test
  void retainsSlotForALiveIndexingLeaseButNotAnExpiredOne() throws Exception {
    var jobs = new IndexingJobStore(jdbc);
    java.util.UUID workspace = java.util.UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'Test')", workspace);
    var job = jobs.create(workspace, "notes.txt", null, "text", "alice");
    try (var alice = guard.acquire("alice", false)) {
      assertThat(jobs.claim(job.id())).isPresent();
    }
    try (var bob = guard.acquire("bob", false);
         var carol = guard.acquire("carol", false)) {
      jdbc.update("update demo_active_users set last_seen = now() - interval '1 hour' where subject = 'alice'");
      assertThatThrownBy(() -> guard.acquire("dave", false))
          .isInstanceOf(DemoAdmission.Rejected.class);
      jdbc.update("update indexing_jobs set lease_expires_at = now() - interval '1 second' where id = ?", job.id());
      try (var dave = guard.acquire("dave", false)) {
        assertThat(dave).isNotNull();
      }
    }
  }

  @Test
  void abortsConnectionIfUnlockFailsDuringRejectedAcquisition() throws Exception {
    var limited = new DemoAdmission(source, 1, Duration.ofMinutes(15), 2, 1, 6);
    try (var alice = limited.acquire("alice", false)) {
      assertThat(alice).isNotNull();
    }
    var connection = spy(source.getConnection());
    doThrow(new java.sql.SQLException("unlock failed"))
        .when(connection).prepareStatement("select pg_advisory_unlock(?, ?)");
    var failingSource = mock(DataSource.class);
    when(failingSource.getConnection()).thenReturn(connection);
    var failingGuard = new DemoAdmission(failingSource, 1, Duration.ofMinutes(15), 2, 1, 6);
    assertThatThrownBy(() -> failingGuard.acquire("bob", false))
        .isInstanceOf(DemoAdmission.Rejected.class)
        .satisfies(error -> assertThat(error.getSuppressed()).hasSize(1));
    verify(connection).abort(any());
  }

  @Test
  void closingLeaseTwiceIsSafe() throws Exception {
    var lease = guard.acquire("alice", false);
    lease.close();
    lease.close();
    assertThat(jdbc.queryForObject("select count(*) from demo_active_requests", Integer.class)).isZero();
  }
}
