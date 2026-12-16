package com.begics.rag.chaos;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.store.IndexingJobStore;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * A store must surface a lost database as an error. Returning "not found" instead would make the API
 * answer 404 for jobs that exist, and the worker would drop them silently.
 */
class DatabaseUnavailableTest {
  // Nothing listens on port 1, so the connection is refused immediately.
  private static final String UNREACHABLE = "jdbc:postgresql://127.0.0.1:1/rag?connectTimeout=1";

  private final IndexingJobStore jobs = new IndexingJobStore(
      new JdbcTemplate(new DriverManagerDataSource(UNREACHABLE, "rag", "rag")));

  @Test
  void lookupFailsInsteadOfReportingTheJobAsMissing() {
    assertThatThrownBy(() -> jobs.get(UUID.randomUUID()))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void workspaceScopedLookupFailsInsteadOfReportingTheJobAsMissing() {
    assertThatThrownBy(() -> jobs.get(UUID.randomUUID(), UUID.randomUUID()))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void creatingAJobFailsLoudly() {
    assertThatThrownBy(() -> jobs.create(UUID.randomUUID(), "notes.txt", "objects/notes.txt", null))
        .isInstanceOf(DataAccessException.class);
  }
}
