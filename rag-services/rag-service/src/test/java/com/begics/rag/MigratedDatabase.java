package com.begics.rag;

import com.begics.rag.testsupport.PostgresDatabase;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;

/** Recreates the production schema in a test database by running the real Flyway migrations. */
public final class MigratedDatabase {
  private MigratedDatabase() {}

  public static DataSource reset(PostgresDatabase database, int embeddingDimensions) {
    DataSource dataSource = database.dataSource();
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .placeholders(Map.of(
            "embeddingDimensions", "1536",
            "targetEmbeddingDimensions", Integer.toString(embeddingDimensions)))
        .load()
        .migrate();
    return dataSource;
  }
}
