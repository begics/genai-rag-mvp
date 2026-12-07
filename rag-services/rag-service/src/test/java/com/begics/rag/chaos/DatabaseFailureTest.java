package com.begics.rag.chaos;

import com.begics.rag.store.IndexingJobStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that database connectivity issues are surfaced clearly rather than
 * causing silent failures. Uses an invalid JDBC URL to confirm connection failures
 * are reported.
 */
@SpringBootTest
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:postgresql://invalid.host:5432/nonexistent",
    "spring.datasource.username=test",
    "spring.datasource.password=test",
    "spring.flyway.enabled=false",
})
class DatabaseFailureTest {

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
