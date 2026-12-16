package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;

class WorkspaceAccessServiceIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private DataSource dataSource;
  private CountingJdbcTemplate jdbc;
  private WorkspaceAccessService service;

  @BeforeEach
  void createDatabaseSchema() {
    dataSource = MigratedDatabase.reset(POSTGRES, 3);
    jdbc = new CountingJdbcTemplate(dataSource);
    service = new WorkspaceAccessService(jdbc);
  }

  @Test
  void repeatedExplicitOwnerReadsOnlyRunTheOwnershipQuery() {
    UUID workspaceId = createWorkspace("owner-subject");
    Authentication owner = authentication("owner-subject");
    jdbc.clearStatements();

    assertThat(service.resolve(owner, workspaceId.toString())).isEqualTo(workspaceId);
    assertThat(jdbc.statementCount()).isEqualTo(1);
    assertThat(jdbc.insertCount()).isZero();
    assertThat(service.resolve(owner, workspaceId.toString())).isEqualTo(workspaceId);
    assertThat(jdbc.statementCount()).isEqualTo(2);
    assertThat(jdbc.insertCount()).isZero();
  }

  @Test
  void validatesExplicitIdsBeforeWritesAndRetainsOwnerDenial() {
    UUID owned = createWorkspace("owner-subject");
    UUID foreign = createWorkspace("other-subject");
    Authentication owner = authentication("owner-subject");
    jdbc.clearStatements();

    assertThatThrownBy(() -> service.resolve(owner, "not-a-uuid"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode().value()).isEqualTo(400));
    assertThat(jdbc.statementCount()).isZero();
    assertThat(service.resolve(owner, owned.toString())).isEqualTo(owned);
    assertThat(jdbc.statementCount()).isEqualTo(1);

    jdbc.clearStatements();
    assertThatThrownBy(() -> service.resolve(owner, foreign.toString()))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode().value()).isEqualTo(403));
    assertThat(jdbc.statementCount()).isEqualTo(1);
    assertThat(jdbc.insertCount()).isZero();
  }

  @Test
  void explicitPersonalWorkspaceAndOmittedWorkspaceStillProvisionLazily() {
    String explicitSubject = "explicit-first-use";
    Authentication explicitOwner = authentication(explicitSubject);
    UUID explicitPersonalId = personalWorkspaceId(explicitSubject);

    assertThat(service.resolve(explicitOwner, explicitPersonalId.toString())).isEqualTo(explicitPersonalId);
    assertThat(jdbc.insertCount()).isEqualTo(2);
    assertThat(jdbc.queryForObject(
        "select count(*) from workspaces where id = ?", Integer.class, explicitPersonalId)).isEqualTo(1);
    assertThat(jdbc.queryForObject("""
        select count(*) from workspace_members
         where workspace_id = ? and subject = ? and role = 'OWNER'
        """, Integer.class, explicitPersonalId, explicitSubject)).isEqualTo(1);

    String defaultSubject = "omitted-first-use";
    jdbc.clearStatements();
    assertThat(service.resolve(authentication(defaultSubject), null)).isEqualTo(personalWorkspaceId(defaultSubject));
    assertThat(jdbc.insertCount()).isEqualTo(2);
  }

  @Test
  void concurrentFirstUseCreatesOnePersonalWorkspaceAndOwnerMembership() throws Exception {
    String subject = "concurrent-first-use";
    UUID expectedId = personalWorkspaceId(subject);
    Authentication owner = authentication(subject);
    TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      var first = executor.submit(() -> resolveAfterStart(ready, start, transactions, owner));
      var second = executor.submit(() -> resolveAfterStart(ready, start, transactions, owner));
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();

      assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(expectedId);
      assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(expectedId);
      assertThat(jdbc.queryForObject(
          "select count(*) from workspaces where id = ?", Integer.class, expectedId)).isEqualTo(1);
      assertThat(jdbc.queryForObject("""
          select count(*) from workspace_members
           where workspace_id = ? and subject = ? and role = 'OWNER'
          """, Integer.class, expectedId, subject)).isEqualTo(1);
    } finally {
      start.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void provisionsPrivateWorkspacesAndEnforcesOwnerOnlyAccess() {
    WorkspaceAccessService access = new WorkspaceAccessService(new JdbcTemplate(dataSource));
    var alice = new TestingAuthenticationToken("alice-sub", null, "ROLE_USER");
    var bob = new TestingAuthenticationToken("bob-sub", null, "ROLE_USER");

    UUID aliceWorkspace = access.resolve(alice, null);
    UUID bobWorkspace = access.resolve(bob, null);
    assertThat(aliceWorkspace).isNotEqualTo(bobWorkspace);
    assertThatThrownBy(() -> access.resolve(bob, aliceWorkspace.toString()))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
        .hasMessageContaining("Workspace access denied");

    var aliceTeam = access.create(alice, "Team");
    assertThat(access.resolve(alice, aliceTeam.id().toString())).isEqualTo(aliceTeam.id());
    assertThatThrownBy(() -> access.resolve(bob, aliceTeam.id().toString()))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  }

  private UUID resolveAfterStart(CountDownLatch ready, CountDownLatch start,
      TransactionTemplate transactions, Authentication owner) throws InterruptedException {
    ready.countDown();
    if (!start.await(10, TimeUnit.SECONDS)) {
      throw new IllegalStateException("Timed out waiting to start provisioning.");
    }
    return transactions.execute(status -> service.resolve(owner, null));
  }

  private UUID createWorkspace(String owner) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'Workspace')", id);
    jdbc.update("insert into workspace_members(workspace_id, subject, role) values (?, ?, 'OWNER')", id, owner);
    return id;
  }

  private static Authentication authentication(String subject) {
    return UsernamePasswordAuthenticationToken.authenticated(
        subject, "", List.of(new SimpleGrantedAuthority("ROLE_USER")));
  }

  private static UUID personalWorkspaceId(String subject) {
    return UUID.nameUUIDFromBytes(("rag-personal-workspace:" + subject).getBytes(StandardCharsets.UTF_8));
  }

  private static final class CountingJdbcTemplate extends JdbcTemplate {
    private final List<String> statements = new CopyOnWriteArrayList<>();

    private CountingJdbcTemplate(DataSource dataSource) {
      super(dataSource);
    }

    @Override
    public int update(String sql, Object... args) {
      statements.add(sql);
      return super.update(sql, args);
    }

    @Override
    public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
      statements.add(sql);
      return super.queryForObject(sql, requiredType, args);
    }

    private int statementCount() {
      return statements.size();
    }

    private long insertCount() {
      return statements.stream()
          .filter(sql -> sql.stripLeading().toLowerCase().startsWith("insert"))
          .count();
    }

    private void clearStatements() {
      statements.clear();
    }
  }
}
