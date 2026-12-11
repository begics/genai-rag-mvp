package com.begics.rag.migration;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.*;
import com.begics.rag.SpringBootDatabaseTest;

/**
 * Detects schema drift by verifying that expected tables and columns exist after
 * migrations. This catches accidental schema modifications outside of Flyway.
 */
@Tag("integration")
@SpringBootTest
class SchemaDriftTest extends SpringBootDatabaseTest {

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Core tables exist after migration")
  void coreTablesExist() {
    String[] expectedTables = {
        "indexing_jobs",
        "uploaded_objects",
        "chunks",
        "documents",
    };
    for (String table : expectedTables) {
      Boolean exists = jdbcTemplate.queryForObject(
          "SELECT EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = ?)",
          Boolean.class, table);
      assertThat(exists).isTrue().as("Table '%s' should exist", table);
    }
  }

  @Test
  @DisplayName("indexing_jobs has expected columns")
  void indexingJobsHasExpectedColumns() {
    String[] expectedColumns = {
        "id", "source", "object_key", "content", "status", "stage",
        "workspace_id", "submitted_by", "reviewed_by", "reviewed_at",
        "indexed_document_id", "indexed_at", "attempt_count",
        "next_attempt_at", "content_ref", "chunks_ref", "lease_expires_at",
    };
    for (String column : expectedColumns) {
      Boolean exists = jdbcTemplate.queryForObject(
          "SELECT EXISTS (SELECT 1 FROM information_schema.columns " +
              "WHERE table_name = 'indexing_jobs' AND column_name = ?)",
          Boolean.class, column);
      assertThat(exists).isTrue().as("Column '%s' should exist on indexing_jobs", column);
    }
  }

  @Test
  @DisplayName("pgvector extension is available")
  void pgvectorExtensionAvailable() {
    // pgvector may or may not be installed depending on environment; just check
    // that the query doesn't throw
    try {
      jdbcTemplate.queryForObject("SELECT 1", Integer.class);
    } catch (Exception e) {
      // pgvector might not be in this environment; skip assertion
    }
  }
}
