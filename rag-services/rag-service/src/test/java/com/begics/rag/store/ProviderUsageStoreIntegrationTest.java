package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.observability.UsageContext;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class ProviderUsageStoreIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag").withUsername("rag").withPassword("rag");

  private JdbcTemplate jdbc;
  private ProviderUsageStore store;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    store = new ProviderUsageStore(jdbc);
  }

  @Test
  void snapshotsPricesAndCorrelatesKnownUsage() {
    jdbc.update("update provider_usage_prices set effective_from = current_date - 1");
    UsageContext context = new UsageContext(UUID.randomUUID(), "rag-live");
    UUID id;
    try (var ignored = context.makeCurrent()) {
      id = store.start("chat", "google/gemma-4-31B-it", false);
    }
    jdbc.update("update provider_usage_prices set input_per_million = 1, output_per_million = 1");
    store.finish(id, true, 1_000_000L, 500_000L);

    var row = jdbc.queryForMap("select * from provider_usage_calls where id = ?", id);
    assertThat(row.get("run_id")).isEqualTo(context.runId());
    assertThat(row.get("suite")).isEqualTo(context.suite());
    assertThat(row.get("retry_visibility")).isEqualTo("unknown");
    assertThat((BigDecimal) row.get("estimated_cost")).isEqualByComparingTo("0.4");
    assertThat(row.get("currency")).isEqualTo("CHF");
    assertThatThrownBy(() -> store.finish(id, true, 1L, 1L)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void leavesAbsentUsageAndUnknownPricesUncosted() {
    UUID unknownModel = store.start("chat", "unknown-model", true);
    store.finish(unknownModel, true, 10L, 20L);
    UUID missingUsage = store.start("rerank", "BAAI/bge-reranker-v2-m3", true);
    store.finish(missingUsage, false, null, null);

    assertThat(jdbc.queryForObject("select count(*) from provider_usage_calls where estimated_cost is null",
        Integer.class)).isEqualTo(2);
    assertThat(jdbc.queryForObject("select outcome from provider_usage_calls where id = ?", String.class,
        missingUsage)).isEqualTo("failed");
  }

  @Test
  void indexingJobPersistsContextForLaterWorkersAndIdempotentReplays() {
    UUID workspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", workspace, "usage");
    var jobs = new IndexingJobStore(jdbc);
    var original = new UsageContext(UUID.randomUUID(), "rag-live");
    UUID id;
    try (var ignored = original.makeCurrent()) {
      id = jobs.create(workspace, "source", null, "content", "tester", null, "same-key").id();
    }
    try (var ignored = new UsageContext(UUID.randomUUID(), "another-suite").makeCurrent()) {
      assertThat(jobs.create(workspace, "source", null, "content", "tester", null, "same-key").id())
          .isEqualTo(id);
    }
    assertThat(jobs.usageContext(id)).contains(original);
    assertThat(store.report(original.runId(), "rag-live", 10, 0).unfinishedJobs()).isEqualTo(1);
  }

  @Test
  void reportsFilteredTotalsAndUncertaintyWithoutCountingOtherRuns() {
    var context = new UsageContext(UUID.randomUUID(), "rag-live");
    UUID known;
    UUID unknown;
    try (var ignored = context.makeCurrent()) {
      known = store.start("chat", "google/gemma-4-31B-it", false);
      unknown = store.start("transcription", "whisper", true);
    }
    store.finish(known, true, 10L, 5L);
    store.finish(unknown, false, null, null);
    store.start("chat", "another-model", false);

    var report = store.report(context.runId(), null, 1, 0);
    assertThat(report.totals().calls()).isEqualTo(2);
    assertThat(report.totals().inputTokens()).isEqualTo(10L);
    assertThat(report.totals().unknownUsage()).isEqualTo(1);
    assertThat(report.totals().unknownCost()).isEqualTo(1);
    assertThat(report.totals().unknownRetries()).isEqualTo(1);
    assertThat(report.totals().failed()).isEqualTo(1);
    assertThat(report.calls()).hasSize(1);
    assertThat(store.report(null, null, 10, 0).totals().calls()).isEqualTo(3);
  }

  @Test
  void keepsConcurrentRunsIsolated() throws Exception {
    var first = new UsageContext(UUID.randomUUID(), "rag-live");
    var second = new UsageContext(UUID.randomUUID(), "agent-live");
    var ready = new CountDownLatch(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var firstCall = executor.submit(() -> { recordConcurrentCall(first, ready, 10L); return null; });
      var secondCall = executor.submit(() -> { recordConcurrentCall(second, ready, 20L); return null; });
      firstCall.get(10, TimeUnit.SECONDS);
      secondCall.get(10, TimeUnit.SECONDS);
    }

    assertThat(store.report(first.runId(), null, 10, 0).totals().inputTokens()).isEqualTo(10L);
    assertThat(store.report(second.runId(), null, 10, 0).totals().inputTokens()).isEqualTo(20L);
    assertThat(UsageContext.current()).isNull();
  }

  private void recordConcurrentCall(UsageContext context, CountDownLatch ready, long tokens)
      throws InterruptedException {
    try (var ignored = context.makeCurrent()) {
      ready.countDown();
      if (!ready.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Concurrent usage test did not start");
      }
      UUID id = store.start("chat", "model", false);
      store.finish(id, true, tokens, 0L);
    }
  }
}
