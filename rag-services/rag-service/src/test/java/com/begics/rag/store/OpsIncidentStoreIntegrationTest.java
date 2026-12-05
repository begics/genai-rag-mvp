package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.service.OpsIncidentService;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class OpsIncidentStoreIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag").withUsername("rag").withPassword("rag");

  @Test
  void isolatesSignalsAndNotesAndRetainsNotesAfterSignalExpiry() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'first'), (?, 'second')", first, second);
    Long feedback = jdbc.queryForObject("""
        insert into answer_feedback(workspace_id, subject, question, answer, helpful)
        values (?, 'user', 'wrong answer', 'answer', false) returning id
        """, Long.class, first);
    jdbc.update("""
        insert into ops_query_measurements(workspace_id, duration_ms, succeeded, failure_stage, failure_stage_duration_ms)
        values (?, 4, false, 'search', 3)
        """, first);
    jdbc.update("insert into ops_query_measurements(workspace_id, duration_ms, succeeded) values (?, 4, false)", second);
    UUID diagnostic = UUID.randomUUID();
    jdbc.update("insert into query_diagnostics(id, workspace_id, detail) values (?, ?, '{}'::jsonb)", diagnostic, first);
    jdbc.update("update ops_query_measurements set diagnostic_id = ? where workspace_id in (?, ?)",
        diagnostic, first, second);
    var service = new OpsIncidentService(new OpsIncidentStore(jdbc));
    assertThat(service.signals(first, 7)).hasSize(2);
    assertThat(service.signals(first, 7)).filteredOn(signal -> signal.type().equals("QUERY_FAILURE"))
        .singleElement().satisfies(signal -> {
          assertThat(signal.diagnosticId()).isEqualTo(diagnostic);
          assertThat(signal.failureStage()).isEqualTo("search");
          assertThat(signal.failureStageDurationMs()).isEqualTo(3);
        });
    assertThat(service.signals(second, 7)).singleElement()
        .satisfies(signal -> {
          assertThat(signal.diagnosticId()).isNull();
          assertThat(signal.failureStage()).isNull();
        });
    jdbc.update("update query_diagnostics set created_at = now() - interval '8 days' where id = ?", diagnostic);
    assertThat(service.signals(first, 7)).filteredOn(signal -> signal.type().equals("QUERY_FAILURE"))
        .singleElement().satisfies(signal -> assertThat(signal.diagnosticId()).isNull());
    var request = new OpsIncidentService.Request("FEEDBACK", feedback, "unknown", "wrong answer", "", "", "", "", "OPEN");
    assertThatThrownBy(() -> service.create(second, "user", request)).isInstanceOf(ResponseStatusException.class);
    UUID id = service.create(first, "user", request);
    assertThat(service.signals(first, 7)).hasSize(1);
    assertThatThrownBy(() -> service.create(first, "user", request)).isInstanceOf(ResponseStatusException.class);
    var resolved = new OpsIncidentService.Request(null, null, "check", "wrong answer", "cause", "fix", "verified", "", "RESOLVED");
    assertThatThrownBy(() -> service.update(second, id, resolved)).isInstanceOf(ResponseStatusException.class);
    service.update(first, id, resolved);
    jdbc.update("delete from answer_feedback where id = ?", feedback);
    assertThat(service.list(first)).singleElement().satisfies(note -> {
      assertThat(note.status()).isEqualTo("RESOLVED");
      assertThat(note.stage()).isEqualTo("check");
      assertThat(note.signalId()).isEqualTo(feedback);
    });
    assertThat(service.list(second)).isEmpty();
    assertThatThrownBy(() -> service.signals(first, 91)).isInstanceOf(ResponseStatusException.class);
  }
}
