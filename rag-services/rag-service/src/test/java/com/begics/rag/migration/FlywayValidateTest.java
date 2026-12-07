package com.begics.rag.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that all Flyway migrations are valid (no broken references, no missing
 * checksums) and can be applied to a clean database. Runs against Testcontainers
 * PostgreSQL to validate migration SQL syntax.
 */
@SpringBootTest
@Testcontainers
class FlywayValidateTest {

  @Container
  static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
      .withDatabaseName("rag_test")
      .withUsername("rag")
      .withPassword("rag");

  @TestConfiguration
  static class TestConfig {
    @Bean
    Flyway flyway(DataSource dataSource) {
      return Flyway.configure()
          .dataSource(dataSource)
          .locations("classpath:db/migration")
          .baselineOnMigrate(true)
          .load();
    }
  }

  @Autowired
  private Flyway flyway;

  @Autowired
  private JdbcTemplate jdbcTemplate;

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
}
