package com.begics.rag.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.testsupport.AbstractApplicationIT;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Checks the schema the running application migrated at startup, with its own Flyway placeholders,
 * so a change made outside Flyway or a wrong placeholder shows up as a failing test.
 */
@SpringBootTest
class SchemaDriftIT extends AbstractApplicationIT {
  @Autowired
  private JdbcTemplate jdbc;

  @Value("${rag.embedding-dimensions}")
  private int embeddingDimensions;

  @Test
  void coreTablesExist() {
    List<String> tables = jdbc.queryForList(
        "select table_name from information_schema.tables where table_schema = 'public'", String.class);

    assertThat(tables).contains("indexing_jobs", "uploaded_objects", "chunks", "documents");
  }

  @Test
  void indexingJobsKeepsTheColumnsTheWorkerDependsOn() {
    List<String> columns = jdbc.queryForList("""
        select column_name from information_schema.columns
        where table_schema = 'public' and table_name = 'indexing_jobs'
        """, String.class);

    assertThat(columns).contains(
        "id", "source", "object_key", "content", "status", "stage",
        "workspace_id", "submitted_by", "reviewed_by", "reviewed_at",
        "indexed_document_id", "indexed_at", "attempt_count",
        "next_attempt_at", "content_ref", "chunks_ref", "lease_expires_at", "traceparent");
  }

  @Test
  void pgvectorIsInstalledAndTheEmbeddingColumnMatchesTheConfiguredDimensions() {
    Integer extensions = jdbc.queryForObject(
        "select count(*) from pg_extension where extname = 'vector'", Integer.class);
    String embeddingType = jdbc.queryForObject("""
        select format_type(a.atttypid, a.atttypmod)
        from pg_attribute a
        where a.attrelid = 'public.chunks'::regclass and a.attname = 'embedding'
        """, String.class);

    assertThat(extensions).isEqualTo(1);
    assertThat(embeddingType).isEqualTo("halfvec(" + embeddingDimensions + ")");
  }
}
