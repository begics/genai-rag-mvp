package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.service.IdempotentCreations;
import com.begics.rag.service.OpsIncidentService;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** A retry with the same Idempotency-Key must not create a second workspace or incident note. */
class IdempotentCreationsIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private JdbcTemplate jdbc;
  private IdempotentCreations creations;
  private TransactionTemplate transactions;
  private UUID workspace;
  private final TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "", "ROLE_USER");
  private final ExecutorService executor = Executors.newFixedThreadPool(2);

  @BeforeEach
  void database() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    creations = new IdempotentCreations(jdbc, new WorkspaceAccessService(jdbc),
        new OpsIncidentService(new OpsIncidentStore(jdbc)));
    workspace = StoreTestData.workspace(jdbc, "ops");
  }

  @AfterEach
  void stop() {
    executor.shutdownNow();
  }

  private <T> T inTransaction(java.util.function.Supplier<T> action) {
    return transactions.execute(status -> action.get());
  }

  private long workspaceCount(String name) {
    return jdbc.queryForObject("select count(*) from workspaces where name = ?", Long.class, name);
  }

  private static OpsIncidentService.Request note(String symptom) {
    return new OpsIncidentService.Request(null, null, "unknown", symptom, "", "", "", "", "OPEN");
  }

  private long incidentCount() {
    return jdbc.queryForObject("select count(*) from ops_incidents where workspace_id = ?", Long.class, workspace);
  }

  @Test
  void aRetryOfCreatingAWorkspaceReturnsTheFirstOne() {
    var first = inTransaction(() -> creations.workspace(alice, "Project Alpha", "key-1"));
    var retry = inTransaction(() -> creations.workspace(alice, "Project Alpha", "key-1"));

    assertThat(retry).isEqualTo(first);
    assertThat(workspaceCount("Project Alpha")).isEqualTo(1);
  }

  @Test
  void withoutAKeyEveryRequestCreatesAWorkspaceAsBefore() {
    inTransaction(() -> creations.workspace(alice, "Same name", null));
    inTransaction(() -> creations.workspace(alice, "Same name", null));

    assertThat(workspaceCount("Same name")).isEqualTo(2);
  }

  @Test
  void theSameKeyForADifferentWorkspaceIsAConflictAndCreatesNothing() {
    inTransaction(() -> creations.workspace(alice, "First", "key-1"));

    assertThatThrownBy(() -> inTransaction(() -> creations.workspace(alice, "Second", "key-1")))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    assertThat(workspaceCount("Second")).isZero();
  }

  @Test
  void keysBelongToTheUserWhoSentThem() {
    var bob = new TestingAuthenticationToken("bob", "", "ROLE_USER");
    var forAlice = inTransaction(() -> creations.workspace(alice, "Shared name", "key-1"));
    var forBob = inTransaction(() -> creations.workspace(bob, "Shared name", "key-1"));

    assertThat(forBob.id()).isNotEqualTo(forAlice.id());
    assertThat(workspaceCount("Shared name")).isEqualTo(2);
  }

  @Test
  void aKeyThatIsNotVisibleAsciiIsRejected() {
    assertThatThrownBy(() -> inTransaction(() -> creations.workspace(alice, "Bad key", "ключ")))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    assertThat(workspaceCount("Bad key")).isZero();
  }

  @Test
  void twoSimultaneousRequestsWithTheSameKeyCreateOneWorkspace() throws Exception {
    CountDownLatch go = new CountDownLatch(1);
    Future<UUID> a = executor.submit(() -> { go.await(); return inTransaction(
        () -> creations.workspace(alice, "Racing", "key-race")).id(); });
    Future<UUID> b = executor.submit(() -> { go.await(); return inTransaction(
        () -> creations.workspace(alice, "Racing", "key-race")).id(); });
    go.countDown();

    assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo(b.get(10, TimeUnit.SECONDS));
    assertThat(workspaceCount("Racing")).isEqualTo(1);
  }

  @Test
  void aRetryOfSavingAnIncidentNoteWithoutASignalReturnsTheFirstNote() {
    UUID first = inTransaction(() -> creations.incident(workspace, "alice", note("Upload failed"), "key-1"));
    UUID retry = inTransaction(() -> creations.incident(workspace, "alice", note("Upload failed"), "key-1"));

    assertThat(retry).isEqualTo(first);
    assertThat(incidentCount()).isEqualTo(1);
  }

  @Test
  void anEditedNoteWithTheSameKeyIsAConflict() {
    inTransaction(() -> creations.incident(workspace, "alice", note("Upload failed"), "key-1"));

    assertThatThrownBy(() -> inTransaction(() -> creations.incident(workspace, "alice", note("Different"), "key-1")))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    assertThat(incidentCount()).isEqualTo(1);
  }

  @Test
  void withoutAKeyNotesWithoutASignalAreStillSeparateNotes() {
    inTransaction(() -> creations.incident(workspace, "alice", note("Same"), null));
    inTransaction(() -> creations.incident(workspace, "alice", note("Same"), null));

    assertThat(incidentCount()).isEqualTo(2);
  }

  @Test
  void expiredKeysArePurgedAndANewRequestThenCreatesAgain() {
    inTransaction(() -> creations.workspace(alice, "Old request", "key-old"));
    jdbc.update("update create_requests set created_at = now() - interval '8 days'");

    creations.purgeOldKeys();
    inTransaction(() -> creations.workspace(alice, "Old request", "key-old"));

    assertThat(workspaceCount("Old request")).isEqualTo(2);
  }
}
