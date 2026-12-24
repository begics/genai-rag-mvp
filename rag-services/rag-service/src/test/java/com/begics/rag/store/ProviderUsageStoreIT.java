package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.observability.UsageContext;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;

class ProviderUsageStoreIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private JdbcTemplate jdbc;
  private ProviderUsageStore store;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    store = new ProviderUsageStore(jdbc);
  }

  @Test
  void pricesMinistralFromTheObservedDateWithoutRewritingOlderCalls() {
    String model = "mistralai/Ministral-3-14B-Instruct-2512";
    jdbc.update("update provider_usage_prices set effective_from = current_date + 1 where model = ?", model);
    UUID older = store.start("chat", model, false);
    store.finish(older, true, 100L, 20L, 1L);
    jdbc.update("update provider_usage_prices set effective_from = current_date where model = ?", model);
    UUID priced = store.start("chat", model, false);
    store.finish(priced, true, 1_000_000L, 500_000L, 1L);
    UUID failed = store.start("chat", model, false);
    store.finish(failed, false, 100L, 20L, 1L);
    UUID missing = store.start("chat", model, false);
    store.finish(missing, false, null, null, 1L);

    assertThat(jdbc.queryForMap("select * from provider_usage_calls where id = ?", older))
        .containsEntry("estimated_cost", null).containsEntry("price_id", null);
    var row = jdbc.queryForMap("select * from provider_usage_calls where id = ?", priced);
    assertThat(row.get("price_id")).isEqualTo("infomaniak-2026-12-05-ministral3");
    assertThat((BigDecimal) row.get("estimated_cost")).isEqualByComparingTo("0.5");
    assertThat(jdbc.queryForObject("select estimated_cost from provider_usage_calls where id = ?",
        BigDecimal.class, failed)).isEqualByComparingTo("0.000038");
    assertThat(jdbc.queryForMap("select * from provider_usage_calls where id = ?", missing))
        .containsEntry("estimated_cost", null).containsEntry("outcome", "failed");
  }

  /** The embedding model in use had no price row, so every embedding call was left uncosted. */
  @Test
  void pricesTheQwenEmbeddingModelInUse() {
    UUID call = store.start("embeddings", "Qwen/Qwen3-Embedding-8B", false);
    store.finish(call, true, 1_000_000L, 0L, 1L);

    var row = jdbc.queryForMap("select * from provider_usage_calls where id = ?", call);
    assertThat(row.get("price_id")).isEqualTo("infomaniak-2026-12-24-qwen3-embedding");
    assertThat((BigDecimal) row.get("estimated_cost")).isEqualByComparingTo("0.07");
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
    store.finish(id, true, 1_000_000L, 500_000L, null);

    var row = jdbc.queryForMap("select * from provider_usage_calls where id = ?", id);
    assertThat(row.get("run_id")).isEqualTo(context.runId());
    assertThat(row.get("suite")).isEqualTo(context.suite());
    assertThat(row.get("retry_visibility")).isEqualTo("unknown");
    assertThat((BigDecimal) row.get("estimated_cost")).isEqualByComparingTo("0.4");
    assertThat(row.get("currency")).isEqualTo("CHF");
    assertThatThrownBy(() -> store.finish(id, true, 1L, 1L, null)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void attributesCallsToTheCurrentQueryOnly() {
    UUID queryId;
    UUID inQuery;
    try (var query = com.begics.rag.observability.QueryDiagnosticContext.open()) {
      queryId = query.queryId();
      inQuery = store.start("chat", "google/gemma-4-31B-it", false);
    }
    UUID outside = store.start("chat", "google/gemma-4-31B-it", false);
    assertThat(jdbc.queryForObject("select query_id from provider_usage_calls where id = ?", UUID.class, inQuery))
        .isEqualTo(queryId);
    assertThat(jdbc.queryForObject("select query_id from provider_usage_calls where id = ?", UUID.class, outside))
        .isNull();
  }

  @Test
  void leavesAbsentUsageAndUnknownPricesUncosted() {
    UUID unknownModel = store.start("chat", "unknown-model", true);
    store.finish(unknownModel, true, 10L, 20L, null);
    UUID missingUsage = store.start("rerank", "BAAI/bge-reranker-v2-m3", true);
    store.finish(missingUsage, false, null, null, 1L);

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
    assertThat(jobs.context(id).orElseThrow().usage()).isEqualTo(original);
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
    store.finish(known, true, 10L, 5L, null);
    store.finish(unknown, false, null, null, 4L);
    store.start("chat", "another-model", false);

    var report = store.report(context.runId(), null, 1, 0);
    assertThat(report.totals().calls()).isEqualTo(2);
    assertThat(report.totals().inputTokens()).isEqualTo(10L);
    assertThat(report.totals().unknownUsage()).isEqualTo(1);
    assertThat(report.totals().unknownCost()).isEqualTo(1);
    assertThat(report.totals().unknownRetries()).isEqualTo(1);
    assertThat(report.totals().httpClientInvocations()).isEqualTo(4L);
    assertThat(report.totals().unknownHttpClientInvocations()).isEqualTo(1);
    assertThat(report.totals().failed()).isEqualTo(1);
    assertThat(report.calls()).hasSize(1);
    assertThat(store.report(context.runId(), null, 10, 0).calls())
        .extracting(entry -> entry.httpClientInvocations()).containsExactlyInAnyOrder(null, 4L);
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

  @Test
  void preservesUnknownCountsForOlderAndInFlightCallsAndRejectsNegativeCounts() {
    UUID older = store.start("chat", "model", false);
    store.finish(older, true, null, null, null);
    UUID inFlight = store.start("transcription", "whisper", false);
    UUID rejected = store.start("rerank", "model", false);
    assertThatThrownBy(() -> store.finish(rejected, true, null, null, -1L))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    store.finish(rejected, false, null, null, 0L);

    var report = store.report(null, null, 10, 0);
    assertThat(report.totals().httpClientInvocations()).isZero();
    assertThat(report.totals().unknownHttpClientInvocations()).isEqualTo(2);
    assertThat(report.calls()).filteredOn(call -> call.id().equals(inFlight))
        .singleElement().satisfies(call -> assertThat(call.httpClientInvocations()).isNull());
  }

  @Test
  void upgradesExistingUsageWithoutInventingInvocationCounts() {
    var dataSource = jdbc.getDataSource();
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
        .placeholders(Map.of("embeddingDimensions", "1536", "targetEmbeddingDimensions", "3"));
    configuration.target("24").load().migrate();
    UUID existing = UUID.randomUUID();
    jdbc.update("""
        insert into provider_usage_calls(id, operation, model, outcome, retry_visibility)
        values (?, 'rerank', 'model', 'success', 'unknown')
        """, existing);

    Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
        .placeholders(Map.of("embeddingDimensions", "1536", "targetEmbeddingDimensions", "3"))
        .load().migrate();

    assertThat(store.report(null, null, 10, 0).calls()).singleElement()
        .satisfies(call -> {
          assertThat(call.id()).isEqualTo(existing);
          assertThat(call.httpClientInvocations()).isNull();
        });
    assertThat(store.report(null, null, 10, 0).totals().unknownHttpClientInvocations()).isEqualTo(1);
  }

  private void recordConcurrentCall(UsageContext context, CountDownLatch ready, long tokens)
      throws InterruptedException {
    try (var ignored = context.makeCurrent()) {
      ready.countDown();
      if (!ready.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Concurrent usage test did not start");
      }
      UUID id = store.start("chat", "model", false);
      store.finish(id, true, tokens, 0L, null);
    }
  }
}
