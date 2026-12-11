package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class QualityEvaluationStoreIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag").withUsername("rag").withPassword("rag");

  @Test
  void claimsOnlyAllowlistedGroundedSamplesAndHonorsTheDailyCap() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    UUID allowedWorkspace = UUID.randomUUID();
    UUID otherWorkspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'allowed'), (?, 'other')",
        allowedWorkspace, otherWorkspace);
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    UUID foreign = UUID.randomUUID();
    String detail = """
        {"question":"q","context":"passage","verification":"ACCEPTED_NOT_PROOF_OF_CORRECTNESS",
         "response":{"answer":"supported answer","sources":[{"documentId":"doc-1",
         "source":"manual.txt","chunk":2,"excerpt":"source excerpt not sent to judge"}]}}
        """;
    String insert = "insert into query_diagnostics(id, workspace_id, detail) values (?, ?, ?::jsonb)";
    jdbc.update(insert, first, allowedWorkspace, detail);
    jdbc.update(insert, second, allowedWorkspace, detail);
    jdbc.update(insert, foreign, otherWorkspace, detail);

    var store = new QualityEvaluationStore(jdbc, new NamedParameterJdbcTemplate(jdbc));
    var claimed = store.claimBatch(List.of(allowedWorkspace), 100, 1, 100);

    assertThat(claimed).hasSize(1);
    assertThat(claimed.getFirst().diagnosticId()).isIn(first, second);
    assertThat(claimed.getFirst().detail()).contains("supported answer");
    assertThat(claimed.getFirst().detail()).contains("manual.txt").doesNotContain("source excerpt not sent to judge");
    assertThat(store.claimBatch(List.of(allowedWorkspace), 100, 1, 100)).isEmpty();
    assertThat(jdbc.queryForObject("select count(*) from rag_quality_evaluations where status = 'SKIPPED'", Long.class))
        .isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from rag_quality_evaluations where diagnostic_id = ?", Long.class,
        foreign)).isZero();
  }
}