package com.begics.rag.chaos;

import com.begics.rag.store.IndexingJobStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.*;

@Tag("integration")
/**
 * Verifies that database connectivity issues are surfaced clearly rather than
 * causing silent failures. Uses an invalid JDBC URL to confirm connection failures
 * are reported.
 */
@SpringJUnitConfig(DatabaseFailureTest.TestConfig.class)
class DatabaseFailureTest {

  @Configuration
  static class TestConfig {
    @Bean
    DriverManagerDataSource dataSource() {
      var dataSource = new DriverManagerDataSource();
      dataSource.setDriverClassName("org.postgresql.Driver");
      dataSource.setUrl("jdbc:postgresql://invalid.host:5432/nonexistent");
      dataSource.setUsername("test");
      dataSource.setPassword("test");
      return dataSource;
    }

    @Bean
    JdbcTemplate jdbcTemplate(DriverManagerDataSource dataSource) {
      return new JdbcTemplate(dataSource);
    }

    @Bean
    IndexingJobStore indexingJobStore(JdbcTemplate jdbcTemplate) {
      return new IndexingJobStore(jdbcTemplate);
    }
  }

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Database connection failure is reported, not swallowed")
  void databaseFailureIsReported() {
    assertThatThrownBy(() -> jdbcTemplate.queryForObject(
        "SELECT 1", Integer.class))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
  }

  @Test
  @DisplayName("IndexingJobStore can be constructed")
  void indexingJobStoreIsNotNull(@Autowired IndexingJobStore store) {
    assertThat(store).isNotNull();
  }
}
