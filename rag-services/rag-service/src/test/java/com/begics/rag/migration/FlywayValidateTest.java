package com.begics.rag.migration;

import com.begics.rag.MigratedDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that all Flyway migrations are valid (no broken references, no missing
 * checksums) and can be applied to a clean database. Runs against Testcontainers
 * PostgreSQL to validate migration SQL syntax.
 */
@Tag("integration")
@Testcontainers
class FlywayValidateTest {

  @Container
  static final PostgreSQLContainer postgres = new PostgreSQLContainer("pgvector/pgvector:pg17")
      .withDatabaseName("rag_test")
      .withUsername("rag")
      .withPassword("rag");

  private static DataSource dataSource;
  private static Flyway flyway;
  private static JdbcTemplate jdbcTemplate;

  @BeforeAll
  static void migrateDatabase() {
    dataSource = MigratedDatabase.reset(postgres, 1536);
    flyway = Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .placeholders(Map.of("embeddingDimensions", "1536", "targetEmbeddingDimensions", "1536"))
        .load();
    jdbcTemplate = new JdbcTemplate(dataSource);
  }

  @Test
  @DisplayName("All Flyway migrations validate successfully")
  void allMigrationsValidate() {
    assertThatNoException().isThrownBy(flyway::validate);
  }

  @Test
  @DisplayName("Repair does not throw when schema is clean")
  void repairDoesNotThrowOnCleanSchema() {
    // validate should pass; repair is a no-op on clean schema
    assertThatNoException().isThrownBy(flyway::validate);
    assertThatNoException().isThrownBy(flyway::repair);
  }

  @Test
  @DisplayName("Database connection is established via Testcontainers")
  void databaseConnectionWorks() {
    Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
    assertThat(result).isEqualTo(1);
  }

  @Test
  void removesRetiredAdmissionTables() {
    Integer count = jdbcTemplate.queryForObject("""
        select count(*) from information_schema.tables
        where table_schema = 'public'
          and table_name in ('demo_active_users', 'demo_active_requests', 'demo_question_rates')
        """, Integer.class);
    assertThat(count).isZero();
  }
}
