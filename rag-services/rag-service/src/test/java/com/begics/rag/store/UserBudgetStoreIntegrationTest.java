package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.observability.BudgetUserContext;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class UserBudgetStoreIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag").withUsername("rag").withPassword("rag");

  @Configuration
  @EnableTransactionManagement
  static class TransactionConfiguration {
    @Bean
    PlatformTransactionManager transactionManager(DataSource dataSource) {
      return new DataSourceTransactionManager(dataSource);
    }
  }

  @Test
  void concurrentAdministratorDecisionsHaveExactlyOneWinner() throws Exception {
    DataSource dataSource = MigratedDatabase.reset(POSTGRES, 3);
    try (var context = new AnnotationConfigApplicationContext()) {
      context.registerBean(DataSource.class, () -> dataSource);
      context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
      context.registerBean(UserBudgetStore.class);
      context.register(TransactionConfiguration.class);
      context.refresh();
      var budgets = context.getBean(UserBudgetStore.class);
      assertThat(AopUtils.isAopProxy(budgets)).isTrue();
      budgets.request("alice", new BigDecimal("10.00"));
      UUID id = budgets.requests("alice").getFirst().id();
      var ready = new CountDownLatch(2);
      var start = new CountDownLatch(1);
      try (var executor = Executors.newFixedThreadPool(2)) {
        var approve = executor.submit(() -> {
          ready.countDown();
          if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start timed out");
          return budgets.decide(id, "approver", true);
        });
        var reject = executor.submit(() -> {
          ready.countDown();
          if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start timed out");
          return budgets.decide(id, "rejecter", false);
        });
        try {
          assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
          start.countDown();
        }
        boolean approved = approve.get(20, TimeUnit.SECONDS);
        boolean rejected = reject.get(20, TimeUnit.SECONDS);
        assertThat(approved).isNotEqualTo(rejected);
        var result = budgets.requests("alice").getFirst();
        assertThat(result.status()).isEqualTo(approved ? "APPROVED" : "REJECTED");
        assertThat(result.decidedBy()).isEqualTo(approved ? "approver" : "rejecter");
        if (approved) {
          assertThat(budgets.summary("alice").budgetChf()).isEqualByComparingTo("10.00");
        } else {
          assertThat(budgets.summary("alice").budgetChf()).isNull();
        }
      }
    }
  }

  @Test
  void attributesCallsAndRequiresAnAdministratorDecisionForAnIncrease() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    var usage = new ProviderUsageStore(jdbc);
    var budgets = new UserBudgetStore(jdbc);
    try (var ignored = BudgetUserContext.open("alice")) {
      var id = usage.start("chat", "google/gemma-4-31B-it", false);
      usage.finish(id, true, 1_000_000L, 0L, 1L);
    }
    try (var ignored = BudgetUserContext.open("bob")) {
      usage.start("chat", "unknown", false);
    }
    assertThat(budgets.summary("alice").estimatedChf()).isEqualByComparingTo("0.20");
    assertThat(budgets.summary("alice").calls()).isEqualTo(1);
    assertThat(budgets.summary("alice").incompleteCalls()).isEqualTo(1);
    assertThat(budgets.summary("bob").estimatedChf()).isEqualByComparingTo("0");
    assertThat(budgets.summary("bob").incompleteCalls()).isEqualTo(1);
    UUID workspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'budget-test')", workspace);
    var jobs = new IndexingJobStore(jdbc);
    try (var ignored = BudgetUserContext.open("alice")) {
      var job = jobs.create(workspace, "test.txt", null, "content", "alice");
      assertThat(new IndexingJobStore(jdbc).context(job.id()).orElseThrow().budgetUser()).isEqualTo("alice");
      var reembed = jobs.createReembed(workspace);
      assertThat(new IndexingJobStore(jdbc).context(reembed.id()).orElseThrow().budgetUser()).isEqualTo("alice");
    }
    assertThat(jobs.context(jobs.create(workspace, "other.txt", null, "content").id()).orElseThrow().budgetUser()).isNull();
    assertThat(budgets.summary("alice").budgetChf()).isNull();
    budgets.request("alice", new BigDecimal("10.00"));
    assertThatThrownBy(() -> budgets.request("alice", new BigDecimal("20.00")))
        .isInstanceOf(IllegalStateException.class);
    var request = budgets.requests("alice").getFirst();
    assertThat(budgets.requests("bob")).isEmpty();
    assertThat(budgets.requests(null)).hasSize(1);
    assertThat(budgets.summary("alice").budgetChf()).isNull();
    assertThat(budgets.decide(request.id(), "admin", true)).isTrue();
    assertThat(budgets.summary("alice").budgetChf()).isEqualByComparingTo("10.00");
    assertThat(budgets.decide(request.id(), "admin", true)).isFalse();
    budgets.request("alice", new BigDecimal("20.00"));
    assertThat(budgets.decide(budgets.requests(null).getFirst().id(), "admin", false)).isTrue();
    assertThat(budgets.summary("alice").budgetChf()).isEqualByComparingTo("10.00");
  }
}
