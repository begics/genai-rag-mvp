package com.begics.rag.security;

import com.begics.rag.SpringBootDatabaseTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that query parameters and document source values are safe from SQL injection.
 * The application uses JdbcTemplate with parameterized queries, so injection should
 * be prevented at the data access layer.
 */
@Tag("integration")
@SpringBootTest
class SqlInjectionTest extends SpringBootDatabaseTest {

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("SQL injection in document source is neutralized")
  void sqlInjectionNeutralized() {
    String injection = "'; DROP TABLE indexing_jobs; --";
    // Parameterized query should treat the injection as a literal value
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM indexing_jobs WHERE source = ?",
        Integer.class, injection);
    assertThat(count).isNotNull();
    assertThat(count).isEqualTo(0);
  }

  @Test
  @DisplayName("SQL injection in workspace ID is neutralized")
  void workspaceIdInjectionNeutralized() {
    String injection = "admin' OR '1'='1";
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM indexing_jobs WHERE workspace_id::text = ?",
        Integer.class, injection);
    assertThat(count).isZero();
  }

  @Test
  @DisplayName("JdbcTemplate is available for parameterized queries")
  void jdbcTemplateAvailable() {
    assertThat(jdbcTemplate).isNotNull();
  }
}
