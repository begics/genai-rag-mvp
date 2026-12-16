package com.begics.rag.migration;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that all Flyway migrations are valid (no broken references, no missing
 * checksums) and can be applied to a clean pgvector database.
 */
class FlywayValidateIT {

  static final PostgresDatabase postgres = SharedPostgres.newDatabase();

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
  @DisplayName("A clean database ends with every migration applied and none pending")
  void noMigrationIsPendingAfterAFullMigration() {
    assertThat(flyway.info().pending()).isEmpty();
    assertThat(flyway.info().applied()).isNotEmpty();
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
