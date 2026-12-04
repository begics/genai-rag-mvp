package com.begics.rag.model;

import java.util.List;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Fails startup when the active embedding provider produces vectors of a different size than the
 * {@code chunks.embedding} column. The column is sized once by Flyway (V13), so a later change of
 * provider or {@code RAG_EMBEDDING_DIMENSIONS} would otherwise only fail on the first insert or query.
 */
@Component
class EmbeddingDimensionCheck implements InitializingBean {
  private final JdbcTemplate jdbc;
  private final Environment environment;

  EmbeddingDimensionCheck(JdbcTemplate jdbc, Environment environment) {
    this.jdbc = jdbc;
    this.environment = environment;
  }

  @Override
  public void afterPropertiesSet() {
    List<Integer> columnDimensions = jdbc.queryForList("""
        select atttypmod from pg_attribute
         where attrelid = to_regclass('chunks') and attname = 'embedding' and not attisdropped
        """, Integer.class);
    if (columnDimensions.isEmpty() || columnDimensions.getFirst() == null || columnDimensions.getFirst() <= 0) {
      return;
    }
    int column = columnDimensions.getFirst();
    int active = EmbeddingDimensions.active(environment);
    if (column != active) {
      throw new IllegalStateException("The chunks.embedding column stores " + column
          + "-dimensional vectors, but provider '" + environment.getProperty("rag.provider", "offline")
          + "' is configured for " + active + " dimensions. Set RAG_EMBEDDING_DIMENSIONS=" + column
          + " or migrate the database for the new embedding model.");
    }
  }
}
