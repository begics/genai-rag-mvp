package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class OpsMetricsStoreIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag").withUsername("rag").withPassword("rag");

  @Test
  void countsOnlyFeedbackForTheWorkspaceAndHalfOpenPeriod() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'first'), (?, 'second')", first, second);
    jdbc.update("""
        insert into answer_feedback(workspace_id, subject, question, answer, helpful, created_at)
        values (?, 'user', 'q', 'a', true, '2026-01-01T00:00:00Z'),
               (?, 'user', 'q', 'a', false, '2026-01-02T00:00:00Z'),
               (?, 'user', 'q', 'a', true, '2026-01-03T00:00:00Z'),
               (?, 'user', 'q', 'a', true, '2026-01-02T00:00:00Z')
        """, first, first, first, second);
    var counts = new OpsMetricsStore(jdbc).feedback(first, Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-03T00:00:00Z"));
    assertThat(counts.total()).isEqualTo(2);
    assertThat(counts.helpful()).isEqualTo(1);
    jdbc.update("""
        insert into ops_query_measurements(workspace_id, duration_ms, succeeded, completed_at)
        values (?, 100, true, '2026-01-01T00:00:00Z'), (?, 300, true, '2026-01-02T00:00:00Z'),
               (?, 500, false, '2026-01-02T00:00:00Z'), (?, 999, true, '2026-01-02T00:00:00Z'),
               (?, 999, true, '2026-01-03T00:00:00Z')
        """, first, first, first, second, first);
    var queries = new OpsMetricsStore(jdbc).queries(first, Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-03T00:00:00Z"));
    assertThat(queries.total()).isEqualTo(3);
    assertThat(queries.completed()).isEqualTo(2);
    assertThat(queries.medianMs()).isEqualTo(200.0);
    assertThat(queries.p95Ms()).isEqualTo(290.0);
    var empty = new OpsMetricsStore(jdbc).queries(second, Instant.parse("2025-01-01T00:00:00Z"),
        Instant.parse("2025-01-02T00:00:00Z"));
    assertThat(empty.total()).isZero();
    assertThat(empty.medianMs()).isNull();
    assertThat(empty.p95Ms()).isNull();
  }

  @Test
  void recordsMeasurementsAndRemovesOnlyExpiredRows() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    UUID workspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'first')", workspace);
    var store = new OpsMetricsStore(jdbc);
    store.record(workspace, 42, true);
    assertThatThrownBy(() -> store.record(workspace, 2, true, null, "search", 1L))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThatThrownBy(() -> store.record(workspace, 2, false, null, null, 1L))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    jdbc.update("""
        insert into ops_query_measurements(workspace_id, duration_ms, succeeded, completed_at)
        values (?, 11, false, now() - interval '91 days')
        """, workspace);
    assertThat(store.deleteExpired()).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from ops_query_measurements", Long.class)).isEqualTo(1);
  }

  @Test
  void reportsCostPerQueryAndCountsQueriesWithUnpricedCallsSeparately() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    UUID workspace = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'costs'), (?, 'other')", workspace, other);
    var store = new OpsMetricsStore(jdbc);
    UUID priced = UUID.randomUUID();
    UUID cached = UUID.randomUUID();
    UUID partly = UUID.randomUUID();
    UUID foreign = UUID.randomUUID();
    store.record(workspace, 10, true, null, null, null, priced);
    store.record(workspace, 10, true, null, null, null, cached);
    store.record(workspace, 10, false, null, null, null, partly);
    store.record(workspace, 10, true, null, null, null, null);
    store.record(other, 10, true, null, null, null, foreign);
    String call = """
        insert into provider_usage_calls(id, query_id, operation, model, outcome, estimated_cost,
                                         retry_visibility, http_client_invocations)
        values (?, ?, 'chat', 'm', ?, ?, 'unknown', ?)
        """;
    jdbc.update(call, UUID.randomUUID(), priced, "success", new java.math.BigDecimal("0.0004"), 1L);
    jdbc.update(call, UUID.randomUUID(), priced, "success", new java.math.BigDecimal("0.0001"), 1L);
    jdbc.update(call, UUID.randomUUID(), partly, "success", new java.math.BigDecimal("0.0002"), 1L);
    jdbc.update(call, UUID.randomUUID(), partly, "success", new java.math.BigDecimal("0.0003"), 2L);
    jdbc.update(call, UUID.randomUUID(), foreign, "success", new java.math.BigDecimal("9"), 1L);

    var costs = store.costs(workspace, Instant.now().minusSeconds(60), Instant.now().plusSeconds(60));

    assertThat(costs.queries()).isEqualTo(3);
    assertThat(costs.pricedQueries()).isEqualTo(2);
    assertThat(costs.calls()).isEqualTo(4);
    assertThat(costs.unpricedCalls()).isEqualTo(1);
    assertThat(costs.medianChf()).isEqualByComparingTo("0.00025");
    assertThat(costs.meanChf()).isEqualByComparingTo("0.00025");
    assertThat(costs.knownTotalChf()).isEqualByComparingTo("0.0010");
  }
}
